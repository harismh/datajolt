// Read-only bulk operators for Jolt's parsed Datalog plan. The engine computes
// candidate domains, intersects shared variables, and verifies cyclic
// witnesses.
#include "candidate_rows.hpp"
#include "join_domain.hpp"
#include "ordered_minimum.hpp"
#include "packed_scan.hpp"
#include "ref_access.hpp"
#include <algorithm>
#include <thread>
#include <atomic>
#include <bit>
#include <cmath>
#include <cstring>
#include <deque>
#include <iomanip>
#include <functional>
#include <limits>
#include <memory>
#include <numeric>
#include <optional>
#include <stdexcept>
#include <string>
#include <type_traits>
#include <vector>
#include <set>
#include <sstream>
#include <sys/stat.h>
#include <unordered_map>
#ifdef DTLV_TRANSACTIONAL
#include "dlmdb.h"
#endif
using namespace bulk;
namespace {
[[maybe_unused]] std::string snapshot_column_identity(bool stable, std::string_view snapshot,
                                    std::string_view prefix) {
  return stable ? std::string(snapshot) + "|" + std::string(prefix) : std::string{};
}

struct Store {
  const size_t candidate_bytes = candidate_budget();
  RefAccess references;
  OrderedMinFiles ordered_minima;
  std::vector<std::unique_ptr<Mapping>> pools;
  std::map<std::string, std::unique_ptr<Column>> columns;
  Store() = default;
  explicit Store(const fs::path &dir) { add(BlobSource(dir)); }
  explicit Store(const BlobSource &source) { add(source); }
  void add(const BlobSource &source) {
    pools.push_back(std::make_unique<Mapping>(source, "strings.bin"));
    Mapping catalog(source, "catalog.tsv");
    require(catalog.size != 0, "Empty bulk catalog");
    std::istringstream f(std::string(catalog.data, catalog.size));
    std::string line, version, trailing;
    uint64_t facts = 0, total = 0;
    require(bool(std::getline(f, line)), "Invalid bulk catalog");
    std::istringstream header(line);
    require(bool(header >> version >> facts) && !(header >> trailing),
            "Invalid bulk catalog");
    const bool mixed = version == v2_magic;
    require(mixed || version == v1_magic, "Invalid bulk catalog");
    int a = 0;
    std::set<std::string> seen;
    while (std::getline(f, line)) {
      std::istringstream fields(line);
      std::string name;
      char type = 0;
      unsigned width = 8;
      uint64_t lo = 0, hi = 0, n = 0;
      require(bool(fields >> name >> type) &&
                  (!mixed || bool(fields >> width)) &&
                  bool(fields >> lo >> hi >> n) && !(fields >> trailing),
              "Truncated attribute catalog");
      require(width <= UINT8_MAX &&
                  valid_value_width(type, static_cast<uint8_t>(width)),
              "Invalid column width");
      require(hi <= INT64_MAX && lo <= hi &&
                  (n ? lo > 0 && n <= hi - lo + 1 : lo == 0 && hi == 0),
              "Invalid attribute range");
      require(seen.insert(name).second &&
                  std::string(mixed ? "slrdt" : "slr").find(type) != std::string::npos,
              "Invalid attribute");
      require(n <= facts - total, "Incomplete bulk catalog");
      auto next = std::make_unique<Column>(source, a++, name, type, width, lo, hi, n);
      next->strings = pools.back().get();
      auto existing = columns.find(name);
      if (existing == columns.end()) {
        columns.emplace(name, std::move(next));
      } else {
        require(existing->second->type == type && !(n && existing->second->count),
                "Overlapping attribute groups " + name);
        if (n)
          existing->second = std::move(next);
      }
      total += n;
    }
    require(f.eof() && total == facts && !columns.empty(),
            "Incomplete bulk catalog");
  }
  const Column *raw_col(const std::string &name) const {
    auto it = columns.find(name);
    require(it != columns.end(), "Unknown bulk attribute " + name);
    return it->second.get();
  }
  const Column *col(const std::string &name) const {
    const auto *c = raw_col(name);
    require(c->type != 't', "Tuple columns require the general Datalog evaluator");
    return c;
  }
};
enum Kind { Nil, Int, String, Key, Bool, Double, Pair };
struct Val {
  Kind k = Nil;
  int64_t i = 0;
  std::string_view s{};
  double d = 0;
};
Val real(double value) { return {Double, 0, {}, value}; }
Val num(int64_t i) { return {Int, i, {}}; }
Val boolean(bool x) { return {Bool, x, {}}; }
bool truth(Val v) { return v.k != Nil && (v.k != Bool || v.i); }
Val cell(const Store &, const Column *c, uint64_t e) {
  if (!c || !c->has(e))
    return {};
  uint64_t raw = c->raw(e);
  if (c->type == 'd') {
    double value;
    std::memcpy(&value, &raw, sizeof(value));
    return real(value);
  }
  if (c->type == 't') {
    const auto &pool = *c->strings;
    require(raw <= pool.size && pool.size - raw >= 16, "Invalid tuple offset");
    return {Pair, 0, {pool.data + raw, 16}};
  }
  if (c->type != 's')
    return num(static_cast<int64_t>(raw));
  const auto &strings = *c->strings;
  if (raw > strings.size || strings.size - raw < 4)
    throw std::runtime_error("Invalid string offset");
  const char *p = strings.data + raw;
  uint32_t n = be32(p);
  if (n > strings.size - raw - 4)
    throw std::runtime_error("Invalid string length");
  return {String, 0, {p + 4, n}};
}
static std::pair<int64_t, int64_t> pair_values(Val v) {
  return {static_cast<int64_t>(be64(v.s.data())), static_cast<int64_t>(be64(v.s.data() + 8))};
}
double floating(Val v) { return v.k == Int ? static_cast<double>(v.i) : v.d; }
bool numeric(Val v) { return v.k == Int || v.k == Double; }
int order(Val a, Val b) {
  if (numeric(a) && numeric(b) && (a.k == Double || b.k == Double)) {
    auto x = floating(a), y = floating(b);
    return (x > y) - (x < y);
  }
  if (a.k != b.k) {
    // Datalevin compares heterogeneous scalars by JVM class name; numbers
    // share its :number tag. Keyword precedes Boolean and String.
    auto rank = [](Kind k) {
      switch (k) {
      case Nil:
        return 0;
      case Int:
      case Double:
        return 1;
      case Key:
        return 2;
      case Bool:
        return 3;
      case String:
        return 4;
      case Pair:
        return 5;
      }
      return 0;
    };
    return rank(a.k) < rank(b.k) ? -1 : 1;
  }
  if (a.k == Pair) {
    const auto x = pair_values(a), y = pair_values(b);
    return (x > y) - (x < y);
  }
  if (a.k != String && a.k != Key)
    return (a.i > b.i) - (a.i < b.i);
  size_t n = std::min(a.s.size(), b.s.size());
  int raw = n ? std::memcmp(a.s.data(), b.s.data(), n) : 0;
  if (!raw)
    return (a.s.size() > b.s.size()) - (a.s.size() < b.s.size());
  // UTF-16 positions supplementary characters before U+E000..U+FFFF.
  for (size_t i = 0; i < n; i++)
    if (a.s[i] != b.s[i]) {
      auto rank = [](unsigned char x) {
        return (x == 0xee || x == 0xef) ? int(x) + 16 : int(x);
      };
      return rank(a.s[i]) < rank(b.s[i]) ? -1 : 1;
    }
  return raw;
}
auto minimum_order(const Store &db, const Column *c) {
  return [&db, c](uint64_t left, uint64_t right) {
    const auto cmp = order(cell(db, c, left), cell(db, c, right));
    return cmp < 0 || (!cmp && left < right);
  };
}

std::string prepare_ordered_minima(Store &db) {
  db.ordered_minima.ensure_workspace();
  size_t prefixes = 0, references = 0, prefix_bytes = 0, reference_bytes = 0;
  size_t reverse_budget = SIZE_MAX;
  if (const char *raw = std::getenv("DATALEVIN_JOLT_ORDERED_MIN_REVERSE_BYTES")) {
    const std::string_view limit(raw);
    auto parsed = std::from_chars(limit.data(), limit.data() + limit.size(), reverse_budget);
    require(parsed.ec == std::errc{} && parsed.ptr == limit.data() + limit.size(),
            "Invalid ordered minimum reverse byte budget");
  }
  for (const auto &[_, column] : db.columns) {
    const auto &c = *column;
    if (c.type == 's' || c.type == 'l') {
      const auto bytes = db.ordered_minima.prepare_prefix(c, minimum_order(db, &c));
      prefixes += bytes != 0;
      prefix_bytes += bytes;
    } else if (c.type == 'r') {
      const auto bytes = db.ordered_minima.prepare_reference(c, reverse_budget - reference_bytes);
      references += bytes != 0;
      reference_bytes += bytes;
    }
  }
  return "{:prefixes " + std::to_string(prefixes) +
         " :prefix-bytes " + std::to_string(prefix_bytes) +
         " :references " + std::to_string(references) +
         " :reference-bytes " + std::to_string(reference_bytes) + "}";
}
std::string unhex(const std::string &s) {
  require(s.size() % 2 == 0, "Invalid encoded text");
  std::string out;
  for (size_t i = 0; i < s.size(); i += 2) {
    auto d = [](char c) {
      if (c >= '0' && c <= '9')
        return c - '0';
      if (c >= 'a' && c <= 'f')
        return c - 'a' + 10;
      throw std::runtime_error("Invalid hex");
    };
    out.push_back(static_cast<char>(d(s[i]) * 16 + d(s[i + 1])));
  }
  return out;
}
size_t nextchar(std::string_view s, size_t i) {
  if (i >= s.size())
    return s.size();
  unsigned char c = s[i];
  return std::min(s.size(), i + (c < 128 ? 1 : c < 224 ? 2 : c < 240 ? 3 : 4));
}
bool like(std::string_view s, std::string_view p) {
  size_t i = 0, j = 0, star = std::string_view::npos, retry = 0;
  while (i < s.size()) {
    if (j < p.size() && p[j] == '%') {
      star = ++j;
      retry = i;
      continue;
    }
    if (j < p.size() && p[j] == '_') {
      ++j;
      i = nextchar(s, i);
      continue;
    }
    bool escape = j < p.size() && p[j] == '!';
    size_t lit = j + size_t(escape);
    if (lit < p.size()) {
      size_t end = nextchar(p, lit);
      auto token = p.substr(lit, end - lit);
      if (s.substr(i, token.size()) == token) {
        i += token.size();
        j = end;
        continue;
      }
    }
    if (star == std::string_view::npos || retry == s.size())
      return false;
    retry = nextchar(s, retry);
    i = retry;
    j = star;
  }
  while (j < p.size() && p[j] == '%')
    ++j;
  return j == p.size() || (j + 1 == p.size() && p[j] == '!');
}

// Split percent-only patterns once; an underscore still needs the code-point
// matcher.
std::function<bool(std::string_view)> compile_like(const std::string &pattern) {
  std::vector<std::string> parts(1);
  bool wildcard = false, single = false;
  for (size_t i = 0; i < pattern.size(); i++) {
    char c = pattern[i];
    if (c == '!') {
      if (++i == pattern.size())
        break;
      c = pattern[i];
      require(c == '!' || c == '%' || c == '_', "Invalid LIKE escape");
    } else if (c == '%') {
      wildcard = true;
      parts.emplace_back();
      continue;
    } else if (c == '_')
      single = true;
    parts.back().push_back(c);
  }
  if (single)
    return [pattern](auto text) { return like(text, pattern); };
  if (!wildcard)
    return [literal = std::move(parts.front())](auto text) {
      return text == literal;
    };
  auto prefix = std::move(parts.front()), suffix = std::move(parts.back());
  std::vector<std::string> middle;
  for (size_t i = 1; i + 1 < parts.size(); i++)
    if (!parts[i].empty())
      middle.push_back(std::move(parts[i]));
  return [prefix = std::move(prefix), suffix = std::move(suffix),
          middle = std::move(middle)](std::string_view text) {
    if (prefix.size() + suffix.size() > text.size() ||
        text.compare(0, prefix.size(), prefix) != 0 ||
        text.compare(text.size() - suffix.size(), suffix.size(), suffix) != 0)
      return false;
    text.remove_prefix(prefix.size());
    text.remove_suffix(suffix.size());
    for (const auto &segment : middle) {
      auto at = text.find(segment);
      if (at == text.npos)
        return false;
      text.remove_prefix(at + segment.size());
    }
    return true;
  };
}

struct Expr {
  char type = 'n';
  std::string text;
  int64_t number = 0;
  double decimal = 0;
  std::vector<Expr> args;
  std::set<std::string> vars() const {
    std::set<std::string> out;
    if (type == 'v')
      out.insert(text);
    for (auto &a : args) {
      auto s = a.vars();
      out.insert(s.begin(), s.end());
    }
    return out;
  }
};
Expr expression(std::istringstream &in) {
  std::string token;
  require(bool(in >> token) && !token.empty(), "Missing expression");
  Expr e;
  e.type = token[0];
  e.text = token.substr(1);
  switch (e.type) {
  case 's':
    e.text = unhex(e.text);
    break;
  case 'i':
    e.number = std::stoll(e.text);
    break;
  case 'b':
  case 'n':
    break;
  case 'd':
    e.decimal = std::stod(e.text);
    require(!std::isnan(e.decimal), "NaN is unsupported in bulk expressions");
    break;
  case 'c':
  case 'l':
  case 'm': {
    size_t n = 0;
    require(bool(in >> n) && (e.type == 'm' ? n <= 2000000 : n < 1000),
            "Invalid expression arity");
    if (e.type == 'm')
      n *= 2;
    for (size_t i = 0; i < n; i++)
      e.args.push_back(expression(in));
    break;
  }
  case 'v':
  case 'k':
  case '$':
  case '_':
    break;
  default:
    throw std::runtime_error("Unknown expression token " + token);
  }
  return e;
}
struct Test {
  std::function<Val(uint64_t)> f;
};
struct Field {
  const Column *col = nullptr;
  bool optional = false;
  Val fallback{};
  int64_t shift = 0;
  std::shared_ptr<const Test> computed;
  char relation_type = 0;
  bool entity() const { return !col && !computed; }
  char type() const {
    if (relation_type)
      return relation_type;
    if (col && col->type == 's')
      return 's';
    if (col && col->type == 'd')
      return 'd';
    return 'i';
  }
  Field() = default;
  explicit Field(const Column *column, bool optional = false, Val fallback = {})
      : col(column), optional(optional), fallback(fallback) {}
};
struct ValueLess {
  bool operator()(Val a, Val b) const { return order(a, b) < 0; }
};
using Row = std::vector<Val>;
struct RowLess {
  bool operator()(const Row &a, const Row &b) const {
    return std::lexicographical_compare(a.begin(), a.end(), b.begin(), b.end(),
                                        ValueLess{});
  }
};
struct InlineRows {
  std::vector<std::string> variables;
  std::vector<std::vector<Expr>> rows;
};
struct Group {
  std::string entity;
  std::shared_ptr<InlineRows> inline_rows;
  std::map<std::string, Field> vars;
  std::vector<const Column *> required;
  std::vector<std::pair<const Column *, Expr>> literals;
  std::vector<std::pair<Field, Field>> repeated;
  std::vector<Expr> filters;
  std::vector<Test> compiled;
  CandidateRows candidates;
  std::map<std::string, Field> joins;
  bool defer_unbound = false;
  bool expensive_text = false;
  uint64_t lo = 1, hi = INT64_MAX;
};
Val field(const Store &db, const Field &f, uint64_t e) {
  if (f.computed)
    return f.computed->f(e);
  if (!f.col)
    return num(e);
  auto x = cell(db, f.col, e);
  if (x.k == Nil && f.optional)
    return f.fallback;
  if (x.k == Int && x.i != INT64_MAX && f.shift)
    return num(x.i - f.shift);
  return x;
}
Val constant(const Expr &x) {
  switch (x.type) {
  case 'n':
    return {};
  case 'b':
    return boolean(x.text == "1");
  case 's':
    return {String, 0, x.text};
  case 'k':
    return {Key, 0, x.text};
  case 'i':
    return num(x.number);
  case 'd':
    return real(x.decimal);
  default:
    throw std::runtime_error("Expected scalar constant");
  }
}
using ResolveField = std::function<Test(const std::string &)>;
Test compile(const Store &db, const ResolveField &resolve, const Expr &e) {
  if (e.type == 'v')
    return resolve(e.text);
  if (e.type != 'c') {
    auto v = constant(e);
    return {[v](auto) { return v; }};
  }
  const auto &op = e.text;
  if (op == "and" || op == "or") {
    using StringTest = std::function<bool(std::string_view)>;
    std::optional<std::string> shared_variable;
    auto compile_like_tree = [&](auto &&self,
                                 const Expr &node) -> std::optional<StringTest> {
      if (node.type != 'c')
        return std::nullopt;
      if (node.text == "like" || node.text == "not-like") {
        if (node.args.size() != 2 || node.args[0].type != 'v' ||
            node.args[1].type != 's')
          return std::nullopt;
        const auto &variable = node.args[0].text;
        if (shared_variable && *shared_variable != variable)
          return std::nullopt;
        shared_variable = variable;
        auto matches = compile_like(node.args[1].text);
        const bool neg = node.text == "not-like";
        return StringTest([matches = std::move(matches), neg](auto text) {
          return matches(text) != neg;
        });
      }
      if ((node.text != "and" && node.text != "or") || node.args.empty())
        return std::nullopt;
      std::vector<StringTest> children;
      children.reserve(node.args.size());
      for (const auto &arg : node.args) {
        auto child = self(self, arg);
        if (!child)
          return std::nullopt;
        children.push_back(std::move(*child));
      }
      const bool both = node.text == "and";
      return StringTest([children = std::move(children), both](auto text) {
        for (const auto &child : children)
          if (child(text) != both)
            return !both;
        return both;
      });
    };
    auto matches = compile_like_tree(compile_like_tree, e);
    if (matches) {
      auto field = resolve(*shared_variable);
      return {[field, matches = std::move(*matches)](auto id) {
        const auto value = field.f(id);
        if (value.k != String)
          throw std::runtime_error("LIKE requires a string input");
        return boolean(matches(value.s));
      }};
    }
  }
  if (op == "missing?") {
    require(e.args.size() == 3 && e.args[0].type == '$' &&
                e.args[2].type == 'k',
            "Invalid missing?");
    auto who = compile(db, resolve, e.args[1]);
    auto col = db.col(e.args[2].text);
    return {[who, col](auto id) { return boolean(!col->has(who.f(id).i)); }};
  }
  if (op == "in" || op == "not-in") {
    require(e.args.size() == 2 && e.args[1].type == 'l',
            "Unsupported bulk membership");
    auto x = compile(db, resolve, e.args[0]);
    std::vector<Val> values;
    for (auto &a : e.args[1].args)
      values.push_back(constant(a));
    const bool string_values = values.size() >= 4 &&
                               std::all_of(values.begin(), values.end(),
                                           [](Val v) { return v.k == String; });
    if (string_values) {
      std::sort(values.begin(), values.end(),
                [](Val a, Val b) { return a.s < b.s; });
      return {[x, values = std::move(values), neg = op == "not-in"](auto id) {
        const auto value = x.f(id);
        const auto found = value.k == String
                               ? std::lower_bound(
                                     values.begin(), values.end(), value,
                                     [](Val candidate, Val key) {
                                       return candidate.s < key.s;
                                     })
                               : values.end();
        const bool matched = found != values.end() && found->s == value.s;
        if (neg)
          return boolean(!matched);
        return matched ? *found : Val{};
      }};
    }
    return {[x, values, neg = op == "not-in"](auto id) {
      Val v = x.f(id);
      for (auto y : values)
        if (!order(v, y))
          return neg ? boolean(!truth(y)) : y;
      return neg ? boolean(true) : Val{};
    }};
  }
  if (op == "like" || op == "not-like") {
    require(e.args.size() == 2 && e.args[1].type == 's',
            "Bulk LIKE requires a literal pattern");
    auto x = compile(db, resolve, e.args[0]);
    auto matches = compile_like(e.args[1].text);
    bool neg = op == "not-like";
    return {[x, matches = std::move(matches), neg](auto id) {
      Val v = x.f(id);
      if (v.k != String)
        throw std::runtime_error("LIKE requires a string input");
      return boolean(matches(v.s) != neg);
    }};
  }
  if (op == "get") {
    require((e.args.size() == 2 || e.args.size() == 3) && e.args[0].type == 'm',
            "Bulk get requires a literal map");
    std::vector<std::pair<Val, Val>> entries;
    const auto &pairs = e.args[0].args;
    entries.reserve(pairs.size() / 2);
    for (size_t i = 0; i < pairs.size(); i += 2)
      entries.emplace_back(constant(pairs[i]), constant(pairs[i + 1]));
    std::sort(entries.begin(), entries.end(), [](const auto &a, const auto &b) {
      return order(a.first, b.first) < 0;
    });
    auto key = compile(db, resolve, e.args[1]);
    auto fallback = e.args.size() == 3 ? compile(db, resolve, e.args[2]) : Test{[](auto) { return Val{}; }};
    return {[entries = std::move(entries), key, fallback](auto id) {
      auto k = key.f(id);
      auto found = std::lower_bound(entries.begin(), entries.end(), k,
                                    [](const auto &entry, Val value) {
                                      return order(entry.first, value) < 0;
                                    });
      return found != entries.end() && !order(found->first, k) ? found->second : fallback.f(id);
    }};
  }
  std::vector<Test> args;
  for (auto &a : e.args)
    args.push_back(compile(db, resolve, a));
  if (op == "and" || op == "or") {
    bool both = op == "and";
    return {[args, both](auto id) {
      Val value = both ? boolean(true) : Val{};
      for (auto &arg : args) {
        if (truth(value) != both)
          break;
        value = arg.f(id);
      }
      return value;
    }};
  }
  if (op == "if") {
    require(args.size() == 3, "Expected three conditional arguments");
    return {[args](auto id) { return args[truth(args[0].f(id)) ? 1 : 2].f(id); }};
  }
  if (op == "some?") {
    require(args.size() == 1, "Expected one presence argument");
    return {[f = args.front()](auto id) { return boolean(f.f(id).k != Nil); }};
  }
  if (op == "ground" || op == "identity") {
    require(args.size() == 1, "Identity requires one argument");
    return args.front();
  }
  if (op == "not") {
    require(args.size() == 1, "Not requires one argument");
    return {[f = args.front()](auto id) { return boolean(!truth(f.f(id))); }};
  }
  if (op == "parse-long" || op == "count") {
    require(args.size() == 1, "Expected one string argument");
    return {[op, f = args.front()](auto id) {
      auto str = f.f(id);
      require(str.k == String, "Expected string argument");
      if (op == "count")
        return num(str.s.size());
      int64_t value;
      auto result = std::from_chars(str.s.data(), str.s.data() + str.s.size(), value);
      if (result.ec != std::errc{} || result.ptr != str.s.data() + str.s.size())
        return Val{};
      return num(value);
    }};
  }
  if (op == "subs") {
    require(args.size() == 2 || args.size() == 3, "Invalid subs arity");
    return {[args](auto id) {
      auto s = args[0].f(id), start = args[1].f(id);
      auto stop = args.size() == 3 ? args[2].f(id) : num(s.s.size());
      require(s.k == String && start.k == Int && stop.k == Int &&
                  start.i >= 0 && stop.i >= start.i &&
                  uint64_t(stop.i) <= s.s.size(), "Invalid subs arguments");
      return Val{String, 0, s.s.substr(start.i, stop.i - start.i)};
    }};
  }
  if (op == "min" || op == "max") {
    require(!args.empty(), "Expected a numeric alternative");
    return {[op, args](auto id) {
      auto best = args[0].f(id);
      for (size_t i = 1; i < args.size(); ++i) {
        auto v = args[i].f(id);
        if (op == "min" ? order(v, best) < 0 : order(v, best) > 0)
          best = v;
      }
      return best;
    }};
  }
  if (op == "datalevin-tpcds.query/substring") {
    require(args.size() == 3, "Substring requires three arguments");
    return {[args](auto id) {
      auto s = args[0].f(id), start = args[1].f(id), length = args[2].f(id);
      require(s.k == String && start.k == Int && length.k == Int &&
                  start.i > 0 && length.i >= 0,
              "Invalid substring arguments");
      size_t i = 0;
      for (int64_t n = 1; n < start.i && i < s.s.size(); ++n)
        i = nextchar(s.s, i);
      size_t end = i;
      for (int64_t n = 0; n < length.i && end < s.s.size(); ++n)
        end = nextchar(s.s, end);
      return Val{String, 0, s.s.substr(i, end - i)};
    }};
  }
  if (op == "datalevin-tpcds.data/sql-key") {
    require(args.size() == 2, "SQL key requires a reference and base");
    return {[args](auto id) {
      auto value = args[0].f(id), base = args[1].f(id);
      require(value.k == Int && base.k == Int, "Invalid SQL key arguments");
      return value.i == INT64_MAX ? value : num(value.i - base.i);
    }};
  }
  if (op == "+" || op == "-" || op == "*" || op == "/" ||
      op == "datalevin-tpcds.query/divide") {
    require(args.size() == 2, "Bulk arithmetic requires two arguments");
    return {[op, args](auto id) {
      auto a = args[0].f(id), b = args[1].f(id);
      require(numeric(a) && numeric(b), "Bulk arithmetic requires numbers");
      if (a.k == Int && b.k == Int && (op == "+" || op == "-" || op == "*")) {
        int64_t result;
        bool overflow = op == "+" ? __builtin_add_overflow(a.i, b.i, &result)
                      : op == "-" ? __builtin_sub_overflow(a.i, b.i, &result)
                                  : __builtin_mul_overflow(a.i, b.i, &result);
        require(!overflow, "Integer overflow in bulk arithmetic");
        return num(result);
      }
      auto x = floating(a), y = floating(b);
      return real(op == "+" ? x + y : op == "-" ? x - y : op == "*" ? x * y : x / y);
    }};
  }
  require(op == "=" || op == "not=" || op == "<" || op == "<=" || op == ">" ||
              op == ">=",
          "Unsupported bulk predicate " + op);
  require(!args.empty(), "Empty comparison");
  return {[op, args](auto id) {
    Val prev = args[0].f(id);
    bool all = true;
    for (size_t i = 1; i < args.size(); i++) {
      Val right = args[i].f(id);
      int c = order(prev, right);
      bool ok = (op == "=" || op == "not=") ? c == 0
                : op == "<"                 ? c < 0
                : op == "<="                ? c <= 0
                : op == ">"                 ? c > 0
                                            : c >= 0;
      all &= ok;
      if (!all)
        break;
      prev = right;
    }
    return boolean(op == "not=" ? !all : all);
  }};
}

Test compile(const Store &db, const Group &group, const Expr &expr) {
  auto resolver = [&](const std::string &name) -> Test {
    auto f = group.vars.at(name);
    return {[&db, f](auto id) { return field(db, f, id); }};
  };
  return compile(db, resolver, expr);
}

struct Minimum {
  std::string op, var;
};
struct GlobalTest {
  std::vector<size_t> dependencies;
  Test test;
};
struct NegativeRows {
  std::shared_ptr<InlineRows> relation;
  std::vector<std::string> keys;
  std::vector<Expr> predicates;
  std::map<Row, std::vector<size_t>, RowLess> by_key;
  const std::vector<Expr> *current = nullptr;
};
struct BoundField {
  size_t owner;
  Field field;
  std::vector<size_t> dependencies;
};
struct Plan {
  Store &db;
  std::vector<Group> groups;
  std::map<std::string, size_t> index;
  std::vector<Expr> predicates;
  std::vector<std::pair<std::string, Expr>> functions;
  std::vector<Minimum> minima;
  std::vector<Expr> projection, having;
  std::vector<std::pair<size_t, bool>> sorting;
  std::vector<std::string> with;
  std::optional<size_t> limit;
  size_t offset = 0;
  char output_shape = 'r';
  std::map<std::string, std::vector<size_t>> occurrences;
  std::vector<GlobalTest> global_filters;
  std::vector<std::shared_ptr<NegativeRows>> negatives;
  std::map<std::string, BoundField> global_bindings;
  std::vector<uint64_t> current_rows;
  mutable std::unordered_map<std::string_view, uint64_t> string_keys;
  explicit Plan(Store &db, const std::string &text) : db(db) {
    std::istringstream lines(text);
    std::string line;
    std::shared_ptr<InlineRows> inline_rows;
    while (std::getline(lines, line)) {
      std::istringstream in(line);
      char op;
      std::string name, attr;
      require(bool(in >> op), "Empty instruction");
      if (op == 'P') {
        require(bool(in >> name >> attr) && name.size() > 1 &&
                    name.front() == 'v',
                "Expected entity variable");
        name.erase(0, 1);
        if (!index.count(name)) {
          index[name] = groups.size();
          groups.emplace_back();
          groups.back().entity = name;
        }
        auto &group = groups[index.at(name)];
        auto c = db.col(attr);
        group.required.push_back(c);
        group.vars.emplace(name, Field{});
        auto value = expression(in);
        if (value.type == 'v') {
          auto [it, added] = group.vars.emplace(value.text, Field{c});
          if (!added)
            group.repeated.push_back({it->second, Field{c}});
        } else if (value.type != '_')
          group.literals.emplace_back(c, std::move(value));
      } else if (op == 'E')
        predicates.push_back(expression(in));
      else if (op == 'F') {
        auto bind = expression(in);
        require(bind.type == 'v', "Expected scalar binding");
        functions.emplace_back(bind.text, expression(in));
      } else if (op == 'A') {
        require(bool(in >> name), "Missing aggregate");
        auto arg = expression(in);
        require((name == "min" || name == "datalevin-bench.core/sql-min") &&
                    arg.type == 'v',
                "Invalid bulk aggregate");
        minima.push_back({name, arg.text});
      } else if (op == 'I' || op == 'N') {
        size_t width;
        require(bool(in >> width) && width && width < 1000, "Invalid inline relation width");
        inline_rows = std::make_shared<InlineRows>();
        for (size_t i = 0; i < width; ++i) {
          auto variable = expression(in);
          require(variable.type == 'v' || variable.type == '_', "Invalid inline relation binding");
          inline_rows->variables.push_back(variable.text);
        }
        if (op == 'I') {
          Group g;
          g.entity = "inline/" + std::to_string(groups.size());
          g.inline_rows = inline_rows;
          groups.push_back(std::move(g));
        } else {
          auto neg = std::make_shared<NegativeRows>();
          neg->relation = inline_rows;
          size_t keys, preds;
          require(bool(in >> keys) && keys <= width, "Invalid anti-join key count");
          for (size_t i = 0; i < keys; ++i) {
            auto variable = expression(in);
            require(variable.type == 'v', "Invalid anti-join key");
            neg->keys.push_back(variable.text);
          }
          require(bool(in >> preds) && preds < 1000, "Invalid anti-join predicate count");
          for (size_t i = 0; i < preds; ++i)
            neg->predicates.push_back(expression(in));
          negatives.push_back(std::move(neg));
        }
      } else if (op == 'V') {
        require(bool(inline_rows), "Inline row without a relation");
        std::vector<Expr> row;
        for (size_t i = 0; i < inline_rows->variables.size(); ++i)
          row.push_back(expression(in));
        inline_rows->rows.push_back(std::move(row));
      } else if (op == 'G')
        projection.push_back(expression(in));
      else if (op == 'H')
        having.push_back(expression(in));
      else if (op == 'W') {
        auto value = expression(in);
        require(value.type == 'v', "Expected a WITH variable");
        with.push_back(value.text);
      } else if (op == 'O') {
        size_t column;
        char direction;
        require(bool(in >> column >> direction) && (direction == 'a' || direction == 'd'),
                "Invalid ordering instruction");
        sorting.push_back({column, direction == 'd'});
      } else if (op == 'L') {
        size_t count;
        require(bool(in >> count), "Invalid limit instruction");
        limit = count;
      } else if (op == 'D') {
        require(bool(in >> offset), "Invalid offset instruction");
      } else if (op == 'Q') {
        require(bool(in >> output_shape) && std::string("rstc").find(output_shape) != std::string::npos,
                "Invalid aggregate result shape");
      } else
        throw std::runtime_error("Unknown instruction");
      std::string rest;
      require(!(in >> rest), "Trailing instruction data");
    }
    require((!minima.empty() || !projection.empty()) && !groups.empty(),
            "Expected patterns and a projection");
    require(minima.empty() || projection.empty(), "Cannot combine bulk projection modes");
    for (auto &g : groups)
      if (g.inline_rows) {
        auto relation = g.inline_rows;
        g.lo = 1;
        g.hi = relation->rows.size();
        for (size_t i = 0; i < relation->variables.size(); ++i) {
          const auto &name = relation->variables[i];
          if (name.empty())
            continue;
          Field field;
          field.relation_type = relation->rows.empty() ? 'n' : relation->rows.front()[i].type;
          for (const auto &row : relation->rows)
            require(row[i].type == field.relation_type,
                    "Mixed types in an inline relation column");
          field.computed = std::make_shared<Test>(Test{
              [relation, i](uint64_t row) { return constant(relation->rows.at(row - 1)[i]); }});
          auto [existing, inserted] = g.vars.emplace(name, field);
          if (!inserted)
            g.repeated.emplace_back(existing->second, field);
        }
      }
    for (auto &[target, fn] : functions) {
      require(fn.type == 'c', "Expected a bulk function call");
      if (fn.text == "get-else") {
        require(fn.args.size() == 4 && fn.args[0].type == '$' &&
                    fn.args[1].type == 'v' && fn.args[2].type == 'k',
                "Invalid bulk get-else arguments");
        auto &gr = groups.at(index.at(fn.args[1].text));
        require(gr.vars.emplace(target, Field{db.col(fn.args[2].text), true,
                                              constant(fn.args[3])})
                    .second,
                "Bulk scalar function requires a fresh binding");
      } else if (fn.text == "datalevin-tpcds.data/sql-key") {
        require(fn.args.size() == 2 && fn.args[0].type == 'v' &&
                    fn.args[1].type == 'i',
                "Invalid bulk SQL key arguments");
        bool found = false;
        for (auto &g : groups) {
          auto source = g.vars.find(fn.args[0].text);
          if (source != g.vars.end()) {
            auto field = source->second;
            require(field.col && field.col->type == 'r' && !field.optional,
                    "SQL key requires a mandatory reference");
            field.shift = fn.args[1].number;
            require(g.vars.emplace(target, field).second,
                    "Bulk scalar function requires a fresh binding");
            found = true;
          }
        }
        require(found, "Unbound SQL key argument");
      } else {
        auto vars = fn.vars();
        auto common = std::find_if(groups.begin(), groups.end(), [&](const Group &g) {
          return std::all_of(vars.begin(), vars.end(),
                             [&](const auto &v) { return g.vars.count(v); });
        });
        Field f;
        if (common != groups.end()) {
          auto resolver = [&](const std::string &name) -> Test {
            auto f = common->vars.at(name);
            return {[this, f](auto id) { return field(this->db, f, id); }};
          };
          f.computed = std::make_shared<Test>(compile(db, resolver, fn));
          require(common->vars.emplace(target, f).second,
                  "Bulk function requires a fresh binding");
        } else {
          std::vector<size_t> dependencies;
          auto compiled = compile_global(fn, dependencies);
          f.computed = std::make_shared<Test>(std::move(compiled));
          require(global_bindings.emplace(target, BoundField{0, f, std::move(dependencies)}).second,
                  "Bulk function requires a fresh binding");
        }
      }
    }
    std::vector<const Expr *> cross_predicates;
    for (const auto &pred : predicates) {
      auto variables = pred.vars();
      auto group =
          std::find_if(groups.begin(), groups.end(), [&](const auto &g) {
            return std::all_of(variables.begin(), variables.end(),
                               [&](const auto &v) { return g.vars.count(v); });
          });
      if (group == groups.end())
        cross_predicates.push_back(&pred);
      else
        group->filters.push_back(pred);
    }
    for (size_t i = 0; i < groups.size(); i++) {
      auto &g = groups[i];
      auto resolver = [&](const std::string &name) -> Test {
        auto f = g.vars.at(name);
        return {[this, f](auto id) { return field(this->db, f, id); }};
      };
      for (auto &pred : g.filters)
        g.compiled.push_back(compile(db, resolver, pred));
      for (auto &[v, f] : g.vars)
        occurrences[v].push_back(i);
      for (auto c : g.required) {
        if (!c->count) {
          g.lo = 1;
          g.hi = 0;
          break;
        }
        g.lo = std::max(g.lo, c->lo);
        g.hi = std::min(g.hi, c->hi);
      }
      g.candidates.set_extent(g.lo, g.hi, db.candidate_bytes);
    }
    current_rows.resize(groups.size());
    for (const auto *pred : cross_predicates) {
      GlobalTest filter;
      filter.test = compile_global(*pred, filter.dependencies);
      global_filters.push_back(std::move(filter));
    }
    for (auto &[v, gs] : occurrences) {
      if (gs.size() <= 1)
        continue;
      std::optional<char> common_type;
      for (auto gi : gs) {
        auto &g = groups[gi];
        const auto &f = g.vars.at(v);
        const auto type = f.type();
        require((!f.computed || f.relation_type) &&
                    (type == 'i' || type == 's' || type == 'd' || type == 'n'),
                "Unsupported shared bulk variable");
        if (type != 'n') {
          require(!common_type || *common_type == type, "Incompatible shared variable types");
          common_type = type;
        }
        require(!f.optional || (f.fallback.k == Int && f.fallback.i > 0),
                "Shared bulk optional references require a positive entity default");
        g.joins[v] = f;
      }
    }
    for (auto &negation : negatives)
      global_filters.push_back(compile_negation(negation));
    // Delay a broad unbound projection or leading-wildcard disjunction when
    // its sole join key can be supplied by a neighbor. Prefix filters and
    // literals remain available as selective starting points.
    auto substring_disjunction = [](const Expr &expr) {
      if (expr.type != 'c' || expr.text != "or" || expr.args.empty())
        return false;
      return std::all_of(
          expr.args.begin(), expr.args.end(), [](const Expr &arg) {
            return arg.type == 'c' && arg.text == "like" &&
                   arg.args.size() == 2 && arg.args[1].type == 's' &&
                   !arg.args[1].text.empty() && arg.args[1].text.front() == '%';
          });
    };
    auto substring_filter = [](const auto &self, const Expr &expr) -> bool {
      if (expr.type != 'c')
        return false;
      if (expr.text == "and" || expr.text == "or")
        return !expr.args.empty() &&
            std::all_of(expr.args.begin(), expr.args.end(),
                        [&](const Expr &arg) { return self(self, arg); });
      return (expr.text == "like" || expr.text == "not-like") &&
          expr.args.size() == 2 && expr.args[1].type == 's' &&
          !expr.args[1].text.empty() && expr.args[1].text.front() == '%';
    };
    for (auto &g : groups) {
      const bool unbound_leaf = g.hi >= g.lo && g.hi - g.lo + 1 >= 32 * zone_size &&
          g.joins.size() == 1 && g.joins.begin()->second.entity() &&
          g.literals.empty() && g.repeated.empty();
      g.defer_unbound = unbound_leaf &&
          std::all_of(g.filters.begin(), g.filters.end(), substring_disjunction);
      g.expensive_text = unbound_leaf && !g.filters.empty() &&
          std::all_of(g.filters.begin(), g.filters.end(),
                      [&](const Expr &expr) { return substring_filter(substring_filter, expr); });
    }
  }
  BoundField bound_field(const std::string &name) const {
    if (auto found = global_bindings.find(name); found != global_bindings.end())
      return found->second;
    for (size_t i = 0; i < groups.size(); ++i)
      if (auto found = groups[i].vars.find(name); found != groups[i].vars.end())
        return {i, found->second, {i}};
    throw std::runtime_error("Unbound bulk variable " + name);
  }

  Test compile_global(const Expr &expr, std::vector<size_t> &deps) const {
    auto resolver = [&](const std::string &name) -> Test {
      auto bound = bound_field(name);
      deps.insert(deps.end(), bound.dependencies.begin(), bound.dependencies.end());
      return {[this, bound](auto) {
        return field(db, bound.field, current_rows[bound.owner]);
      }};
    };
    return compile(db, resolver, expr);
  }

  GlobalTest compile_negation(const std::shared_ptr<NegativeRows> &neg) const {
    GlobalTest filter;
    const auto &vars = neg->relation->variables;
    std::vector<size_t> key_columns;
    std::vector<Test> keys, tests;
    auto outer = [&](const std::string &name) -> Test {
      auto bound = bound_field(name);
      filter.dependencies.insert(filter.dependencies.end(), bound.dependencies.begin(),
                                 bound.dependencies.end());
      return {[this, bound](auto) {
        return field(db, bound.field, current_rows[bound.owner]);
      }};
    };
    for (const auto &key : neg->keys) {
      auto found = std::find(vars.begin(), vars.end(), key);
      require(found != vars.end(), "Missing anti-join key");
      key_columns.push_back(found - vars.begin());
      keys.push_back(outer(key));
    }
    for (size_t i = 0; i < neg->relation->rows.size(); ++i) {
      const auto &values = neg->relation->rows[i];
      Row key;
      for (auto column : key_columns)
        key.push_back(constant(values[column]));
      neg->by_key[std::move(key)].push_back(i);
    }
    auto local_or_outer = [&](const std::string &name) -> Test {
      auto found = std::find(vars.begin(), vars.end(), name);
      if (found == vars.end())
        return outer(name);
      size_t i = found - vars.begin();
      return {[neg, i](auto) { return constant(neg->current->at(i)); }};
    };
    for (const auto &pred : neg->predicates)
      tests.push_back(compile(db, local_or_outer, pred));
    filter.test = {[neg, keys = std::move(keys), tests = std::move(tests)](auto) {
      Row key;
      for (auto &project : keys)
        key.push_back(project.f(0));
      auto candidates = neg->by_key.find(key);
      if (candidates == neg->by_key.end())
        return boolean(true);
      for (auto i : candidates->second) {
        neg->current = &neg->relation->rows[i];
        if (std::all_of(tests.begin(), tests.end(),
                        [](const Test &test) { return truth(test.f(0)); }))
          return boolean(false);
      }
      return boolean(true);
    }};
    return filter;
  }

  uint64_t joinval(const Field &f, uint64_t e) const {
    if (f.entity())
      return e;
    if (f.optional && !f.col->has(e))
      return f.fallback.i;
    if (f.type() == 's') {
      auto text = field(db, f, e).s;
      return string_keys.try_emplace(text, string_keys.size() + 1).first->second;
    }
    if (f.type() == 'd') {
      double number = floating(field(db, f, e));
      if (number == 0)
        return 0;
      uint64_t raw;
      std::memcpy(&raw, &number, sizeof(raw));
      return raw;
    }
    return f.shift || f.computed ? field(db, f, e).i : f.col->raw(e);
  }
  using Domains = std::map<std::string, Bits>;
  using Constraint = std::pair<const Bits *, Field>;
  template <class F>
  bool try_alternate_reference(const Group &group, const Constraint &singleton,
                               const std::vector<Constraint> &constraints, F emit) {
    constexpr uint64_t samples = 512;
    constexpr uint64_t minimum_width = 1u << 20;
    const auto width = group.hi >= group.lo ? group.hi - group.lo + 1 : 0;
    if (width < minimum_width || singleton.first->count != 1 ||
        (group.compiled.empty() && group.literals.empty()) ||
        !direct_reference(group, singleton.second))
      return false;
    const auto &original = *singleton.second.col;
    const auto key = singleton.first->keys.front();
    for (const auto &alternative : constraints) {
      const auto &[keys, field] = alternative;
      if (keys->count < ExactRefLimits::min_keys ||
          keys->count > ExactRefLimits::max_keys || !keys->narrow() ||
          !direct_reference(group, field) || field.col == &original)
        continue;
      const auto step = width / samples;
      uint64_t original_hits = 0, alternate_hits = 0;
      for (uint64_t i = 0; i < samples; ++i) {
        const auto id = group.lo + i * step + step / 2;
        original_hits += original.has(id) && original.raw(id) == key;
        alternate_hits += field.col->has(id) && keys->has(field.col->raw(id));
      }
      if ((alternate_hits + 4) * 8 >= original_hits)
        return false;
      // Cold postings scan a whole column. Allow a build only if the
      // original anchor would check enough rows to offset that linear work.
      const auto max_build_rows = 3 * original_hits * step;
      return db.references.visit_exact(*field.col, group.lo, group.hi, keys->keys,
                                       max_build_rows,
                                       [&](uint64_t id) { emit(id, alternative); });
    }
    return false;
  }

  template <class Scan, class Emit>
  void scan_packed_ranges(Group &g, uint64_t begin, uint64_t end,
                          Scan scan, Emit emit) {
    constexpr size_t minimum_rows = 1u << 20;
    const auto middle = begin + (end - begin) / 2;
    const auto blocks = (end - middle + 63) / 64;
    const auto bytes = blocks * sizeof(uint64_t);
    auto serial = [&] { scan(begin, end, emit); };
    if (end - begin < minimum_rows || !g.candidates.empty() ||
        bytes > db.candidate_bytes / 2) {
      serial();
      return;
    }

    std::vector<uint64_t> later;
    std::atomic<bool> cancelled{false};
    std::exception_ptr error;
    // The worker consumes immutable column bytes only. Packed match bits
    // are bounded even when every row in the second half qualifies.
    std::thread worker;
    try {
      later.resize(blocks);
      worker = std::thread([&] {
        try {
          for (size_t i = 0; i < blocks; ++i) {
            if ((i & 63) == 0 && cancelled.load(std::memory_order_relaxed))
              break;
            const auto row = middle + i * 64;
            uint64_t word = 0;
            scan(row, std::min(end, row + 64),
                 [&](uint64_t id) { word |= uint64_t(1) << (id - row); });
            later[i] = word;
          }
        } catch (...) {
          error = std::current_exception();
        }
      });
    } catch (const std::bad_alloc &) {
      serial();
      return;
    } catch (const std::system_error &) {
      std::vector<uint64_t>().swap(later);
      serial();
      return;
    }

    g.candidates.set_budget(db.candidate_bytes - bytes);
    try {
      constexpr size_t cancellation_stride = 4096;
      for (auto block = begin; block < middle; block += cancellation_stride) {
        if (cancelled.load(std::memory_order_relaxed))
          break;
        scan(block, std::min(middle, block + cancellation_stride), emit);
      }
      worker.join();
      if (error) {
        // Check the second range serially to preserve left-to-right errors.
        scan(middle, end, emit);
        g.candidates.set_budget(db.candidate_bytes);
        return;
      }
      for (size_t i = 0; i < blocks; ++i) {
        auto word = later[i];
        while (word) {
          emit(middle + i * 64 + __builtin_ctzll(word));
          word &= word - 1;
        }
      }
    } catch (...) {
      cancelled.store(true, std::memory_order_relaxed);
      if (worker.joinable())
        worker.join();
      throw;
    }
    g.candidates.set_budget(db.candidate_bytes);
  }

  template <class Matches, class Emit>
  void scan_packed(Group &g, uint64_t begin, uint64_t end,
                   Matches matches, Emit emit) {
    scan_packed_ranges(g, begin, end, [&](uint64_t lo, uint64_t hi, auto accept) {
      for (auto id = lo; id < hi; ++id)
        if (matches(id))
          accept(id);
    }, emit);
  }

  std::vector<std::string> filter(Group &g, Domains &domains, bool first) {
    std::vector<Constraint> constraints;
    for (auto &[var, f] : g.joins)
      if (auto it = domains.find(var); it != domains.end())
        constraints.emplace_back(&it->second, f);
    std::sort(constraints.begin(), constraints.end(),
              [](auto &x, auto &y) { return x.first->count < y.first->count; });
    std::vector<std::pair<const Column *, Val>> constants;
    if (first) {
      for (auto &[col, x] : g.literals)
        constants.push_back({col, constant(x)});
    }
    auto keep = [&](uint64_t id, const Constraint *proven = nullptr,
                    bool present = false) {
      if (first && !present)
        for (auto c : g.required)
          if ((!proven || c != proven->second.col) && !c->has(id))
            return false;
      for (const auto &constraint : constraints)
        if (&constraint != proven &&
            !constraint.first->has(joinval(constraint.second, id)))
          return false;
      if (first) {
        for (auto &[c, x] : constants)
          if (order(cell(db, c, id), x))
            return false;
        for (auto [left, right] : g.repeated)
          if (order(field(db, left, id), field(db, right, id)))
            return false;
        for (auto &t : g.compiled)
          if (!truth(t.f(id)))
            return false;
      }
      return true;
    };
    // Parallel filtering must avoid string key interning and any closure
    // that reads plan-local row bindings. The remaining local predicates
    // were compiled against this group's immutable values.
    const bool safe_parallel_residual =
        std::none_of(g.vars.begin(), g.vars.end(), [](const auto &entry) {
          return bool(entry.second.computed);
        }) &&
        std::none_of(constraints.begin(), constraints.end(), [](const auto &item) {
          return item.second.type() == 's';
        });
    auto scan_with_residual = [&](uint64_t begin, uint64_t end, auto anchor,
                                  const Constraint *proven) {
      const auto &column = *proven->second.col;
      const auto mapped_presence = [&](const Column *c) {
        return c->present.data && begin >= c->lo && end - 1 <= c->hi;
      };
      if (end - begin >= 128 && mapped_presence(&column) &&
          std::all_of(g.required.begin(), g.required.end(), mapped_presence)) {
        const auto &keys = *proven->first;
        auto scan = [&](auto singleton) {
          auto visit = [&](uint64_t lo, uint64_t hi, auto accept) {
            while (lo < hi) {
              const auto n = unsigned(std::min(uint64_t(64), hi - lo));
              auto selected = packed_presence(column.present.data, lo - column.lo, n);
              for (auto c : g.required)
                if (c != &column && selected)
                  selected &= packed_presence(c->present.data, lo - c->lo, n);
              const char *values = column.values.data + (lo - column.lo) * sizeof(uint32_t);
              if constexpr (decltype(singleton)::value) {
                if (selected)
                  selected &= packed_equal(values, n, keys.keys.front());
              }
              while (selected) {
                const auto bit = __builtin_ctzll(selected);
                if ((decltype(singleton)::value || keys.has_narrow_bitmap(packed_reference(values, bit))) &&
                    keep(lo + bit, proven, true))
                  accept(lo + bit);
                selected &= selected - 1;
              }
              lo += n;
            }
          };
          auto emit = [&](uint64_t id) { g.candidates.add(id); };
          if (safe_parallel_residual)
            scan_packed_ranges(g, begin, end, visit, emit);
          else
            visit(begin, end, emit);
        };
        if (keys.count == 1)
          scan(std::true_type{});
        else
          scan(std::false_type{});
        return;
      }
      if (safe_parallel_residual)
        scan_packed(g, begin, end,
                    [&](uint64_t id) { return anchor(id) && keep(id, proven); },
                    [&](uint64_t id) { g.candidates.add(id); });
      else
        for (auto id = begin; id < end; ++id)
          if (anchor(id) && keep(id, proven))
            g.candidates.add(id);
    };

    size_t old = g.candidates.size();
    if (first) {
      auto visit = [&](uint64_t id) {
        if (keep(id))
          g.candidates.add(id);
      };
      const Bits *entity = nullptr;
      const Constraint *sparse_reference = nullptr;
      const Constraint *dense_reference = nullptr;
      const auto width = g.hi >= g.lo ? g.hi - g.lo + 1 : 0;
      for (const auto &constraint : constraints) {
        const auto &[bits, field] = constraint;
        if (field.entity() &&
            (bits->count <= Bits::sparse_limit || bits->count <= width / 8))
          entity = bits;
        else if (!sparse_reference && field.col && field.col->type == 'r' &&
                 !field.optional && !field.shift && bits->narrow() && bits->count &&
                 bits->count <= Bits::sparse_limit) {
          sparse_reference = &constraint;
        } else if (!dense_reference && field.col && field.col->type == 'r' &&
                   field.col->value_bytes == 4 && field.col->sparse_values.empty() &&
                   !field.optional && !field.shift && !field.computed &&
                   !field.relation_type && bits->narrow() &&
                   bits->count > Bits::sparse_limit && width >= zone_size &&
                   g.lo >= field.col->lo && g.hi <= field.col->hi) {
          dense_reference = &constraint;
        }
      }
      auto emit_proven = [&](uint64_t id, const Constraint &proven) {
        if (keep(id, &proven))
          g.candidates.add(id);
      };
      if (entity) {
        entity->visit(g.lo, g.hi, visit);
      } else if (sparse_reference && g.hi <= UINT32_MAX &&
                 try_alternate_reference(g, *sparse_reference, constraints, emit_proven)) {
        // The exact alternative already emitted its matching rows.
      } else if (sparse_reference && g.hi <= UINT32_MAX &&
                 sparse_reference->second.col->value_bytes == 4 &&
                 width > 32 * zone_size) {
        const auto *keys = sparse_reference->first;
        const auto &field = sparse_reference->second;
        const auto &column = *field.col;
        // Domains with two to four keys still use the generic loop. A
        // singleton can use packed equality instead of a domain lookup.
        constexpr size_t min_prefilter_keys = 5;
        if ((keys->count > 1 && keys->count < min_prefilter_keys) || field.computed ||
            field.relation_type || !column.sparse_values.empty()) {
          db.references.visit(column, g.lo, g.hi, keys->keys, visit);
        } else {
          const auto *present =
              reinterpret_cast<const unsigned char *>(column.present.data);
          auto matched = [&](uint64_t id) {
            if (keep(id, sparse_reference))
              g.candidates.add(id);
          };
          // Zone ranges and directory buckets can contain nonmembers. Check
          // the packed anchor before running the generic checks for the row.
          if (keys->count == 1) {
            const auto key = keys->keys.front();
            auto matches = [&](uint64_t id) {
              const auto row = id - column.lo;
              uint32_t value;
              std::memcpy(&value, column.values.data + row * sizeof(value), sizeof(value));
              return value == key && (present[row >> 3] & (1u << (row & 7)));
            };
            db.references.visit(column, g.lo, g.hi, keys->keys,
                [&](uint64_t id) { if (matches(id)) matched(id); }, matched,
                [&](uint64_t begin, uint64_t end) {
                  scan_with_residual(begin, end, matches, sparse_reference);
                });
          } else {
            // Prefer presence first for hole-heavy columns. On mostly
            // populated columns a narrow domain usually rejects more rows.
            auto scan = [&](auto presence_first) {
              auto matches = [&](uint64_t id) {
                const auto row = id - column.lo;
                auto occupied = [&] {
                  return (present[row >> 3] & (1u << (row & 7))) != 0;
                };
                if constexpr (decltype(presence_first)::value)
                  if (!occupied())
                    return false;
                uint32_t value;
                std::memcpy(&value, column.values.data + row * sizeof(value), sizeof(value));
                return keys->has_narrow_bitmap(value) &&
                       (decltype(presence_first)::value || occupied());
              };
              db.references.visit(column, g.lo, g.hi, keys->keys,
                  [&](uint64_t id) { if (matches(id)) matched(id); }, matched,
                  [&](uint64_t begin, uint64_t end) {
                    scan_with_residual(begin, end, matches, sparse_reference);
                  });
            };
            if (column.count < (column.hi - column.lo + 1) / 2)
              scan(std::true_type{});
            else
              scan(std::false_type{});
          }
        }
      } else if (dense_reference) {
        // The anchor proves its column presence and domain membership before
        // entering the generic residual checks for this row.
        const auto *keys = dense_reference->first;
        const auto &column = *dense_reference->second.col;
        const auto offset = g.lo - column.lo;
        const char *values = column.values.data + offset * sizeof(uint32_t);
        const auto *present = reinterpret_cast<const unsigned char *>(column.present.data);
        auto matches = [&](uint64_t id) {
          const auto i = id - g.lo;
          const auto row = offset + i;
          if ((present[row >> 3] & (1u << (row & 7))) == 0)
            return false;
          uint32_t value;
          std::memcpy(&value, values + i * sizeof(value), sizeof(value));
          return keys->has_narrow_bitmap(value);
        };
        scan_with_residual(g.lo, g.hi + 1, matches, dense_reference);
      } else {
        for (auto id = g.lo; id <= g.hi; ++id)
          visit(id);
      }
    } else
      g.candidates.retain(keep);
    if (!first && old == g.candidates.size())
      return {};
    std::vector<std::string> narrowed;
    for (auto &[var, f] : g.joins) {
      Bits next;
      const auto field = f;
      auto found = domains.find(var);
      auto project = [&](auto value) {
        if (found != domains.end() && found->second.count) {
          // Every survivor passed this domain constraint. Once projection has
          // seen all input keys, this field's output cannot grow.
          const auto limit = found->second.count;
          g.candidates.any([&](auto id) {
            next.add(value(id));
            return next.count == limit;
          });
        } else
          g.candidates.each([&](auto id) { next.add(value(id)); });
      };
      if (f.entity())
        project([](auto id) { return id; });
      else if (direct_reference(g, f))
        project([&reference = f](auto id) { return reference.col->raw(id); });
      else
        project([&](auto id) { return joinval(field, id); });
      if (found == domains.end() || next.count < found->second.count) {
        domains[var] = std::move(next);
        narrowed.push_back(var);
      }
    }
    return narrowed;
  }
  static bool direct_reference(const Group &group, const Field &field) {
    return field.col && field.col->type == 'r' && field.col->value_bytes == 4 &&
        field.col->sparse_values.empty() && !field.optional && !field.shift &&
        !field.computed && !field.relation_type && group.lo >= field.col->lo &&
        group.hi <= field.col->hi;
  }

  static bool simple_string_membership(const Group &group, const Expr &expr) {
    if (expr.type != 'c' || expr.text != "in" || expr.args.size() != 2 ||
        expr.args[0].type != 'v' || expr.args[1].type != 'l')
      return false;
    const auto found = group.vars.find(expr.args[0].text);
    if (found == group.vars.end())
      return false;
    const auto &field = found->second;
    return field.col && field.col->type == 's' && !field.optional &&
           !field.shift && !field.computed && !field.relation_type;
  }

  static bool small_reference_output(const Group &group, const Domains &domains,
                                     uint64_t leaf_width, size_t &sample_budget,
                                     bool sample_membership = false) {
    const Bits *keys = nullptr;
    const Column *column = nullptr;
    for (const auto &[var, field] : group.joins)
      if (auto it = domains.find(var);
          it != domains.end() && it->second.narrow() && it->second.count &&
          (!keys || it->second.count < keys->count) && direct_reference(group, field)) {
        keys = &it->second;
        column = field.col;
      }
    constexpr uint64_t sample_size = 512;
    constexpr uint64_t margin = 4;
    const uint64_t width = group.hi - group.lo + 1;
    if (!keys || width < sample_size || width / 16 > leaf_width ||
        !sample_budget)
      return false;
    --sample_budget;
    // A matching row may contribute at most one entity to the leaf.
    // Require a wide margin before paying for the producer ahead of the leaf.
    const auto step = width / sample_size;
    const auto limit = leaf_width / 4 / step;
    uint64_t hits = margin;
    for (uint64_t i = 0; i < sample_size && hits < limit; ++i) {
      const auto id = group.lo + i * step + step / 2;
      if (!column->has(id) || !keys->has(column->raw(id)))
        continue;
      if (sample_membership) {
        if (!std::all_of(group.required.begin(), group.required.end(),
                         [&](const Column *required) { return required->has(id); }))
          continue;
        try {
          if (!std::all_of(group.compiled.begin(), group.compiled.end(),
                           [&](const Test &test) { return truth(test.f(id)); }))
            continue;
        } catch (const std::exception &) {
          return false;
        }
      }
      ++hits;
    }
    return hits < limit;
  }

  // Intersect domains until no local row can lose support in an adjacent group.
  bool reduce() {
    std::vector<size_t> seq;
    for (size_t i = 0; i < groups.size(); i++)
      seq.push_back(i);
    Domains domains;
    auto cost = [&](const Group &g) {
      uint64_t width = g.hi >= g.lo ? g.hi - g.lo + 1 : 0;
      auto best = width;
      for (const auto &[var, field] : g.joins) {
        auto it = domains.find(var);
        if (it == domains.end())
          continue;
        const auto count = it->second.count;
        if (field.entity())
          best = std::min<uint64_t>(best, count);
        else if (!field.optional && count <= Bits::sparse_limit)
          best = std::min(best, width / 32 + count);
      }
      if (g.defer_unbound && !domains.count(g.entity))
        return UINT64_MAX / 2 + width / 2;
      return best;
    };
    // Limit speculative column reads to eight 512-position samples per plan.
    size_t sample_budget = 8;
    std::deque<size_t> queue;
    std::vector<bool> initialized(groups.size()), queued(groups.size());
    auto schedule_consumers = [&](size_t publisher,
                                  const std::vector<std::string> &narrowed) {
      for (const auto &var : narrowed) {
        for (auto i : occurrences.at(var))
          if (i != publisher && initialized[i] && !queued[i]) {
            queue.push_back(i);
            queued[i] = true;
          }
      }
    };
    for (size_t pos = 0; pos < seq.size(); pos++) {
      auto chosen =
          std::min_element(seq.begin() + pos, seq.end(), [&](auto a, auto b) {
            return cost(groups[a]) < cost(groups[b]);
          });
      const auto &leaf = groups[*chosen];
      const bool literal_leaf = leaf.hi >= leaf.lo &&
          leaf.hi - leaf.lo + 1 >= 32 * zone_size &&
          leaf.joins.size() == 1 && leaf.joins.begin()->second.entity() &&
          leaf.filters.empty() && leaf.repeated.empty() && leaf.literals.size() == 1 &&
          leaf.literals.front().first->type == 's' && leaf.literals.front().second.type == 's';
      if (sample_budget && (leaf.expensive_text || literal_leaf) &&
          !domains.count(leaf.entity)) {
        const auto width = leaf.hi - leaf.lo + 1;
        auto source = std::find_if(seq.begin() + pos, seq.end(), [&](auto i) {
          const auto &neighbor = groups[i];
          auto edge = neighbor.joins.find(leaf.entity);
          if (edge == neighbor.joins.end() || !direct_reference(neighbor, edge->second) ||
              neighbor.hi < neighbor.lo || !neighbor.literals.empty() ||
              !neighbor.repeated.empty())
            return false;
          if (literal_leaf) {
            if (neighbor.filters.empty() ||
                !std::all_of(neighbor.filters.begin(), neighbor.filters.end(),
                    [&](const Expr &expr) { return simple_string_membership(neighbor, expr); }))
              return false;
          } else if (!neighbor.filters.empty()) {
            return false;
          }
          return small_reference_output(neighbor, domains, width, sample_budget, literal_leaf);
        });
        if (source != seq.end())
          chosen = source;
      }
      std::iter_swap(seq.begin() + pos, chosen);
      const auto i = seq[pos];
      auto &g = groups[i];
      const auto narrowed = filter(g, domains, true);
      if (g.candidates.empty())
        return false;
      initialized[i] = true;
      schedule_consumers(i, narrowed);
    }
    // Later groups saw the current domains on their first visit. Only earlier
    // consumers, and consumers of subsequent reductions, need another pass.
    while (!queue.empty()) {
      const auto i = queue.front();
      queue.pop_front();
      queued[i] = false;
      const auto narrowed = filter(groups[i], domains, false);
      if (groups[i].candidates.empty())
        return false;
      schedule_consumers(i, narrowed);
    }
    return true;
  }
  // The incidence graph joins an entity group to each shared variable it binds.
  // On a forest the reduced domains have full witnesses. A cycle needs
  // verification.
  bool cyclic() const {
    std::vector<int> parents(groups.size());
    for (size_t i = 0; i < parents.size(); i++)
      parents[i] = i;
    auto root = [&](int n) {
      while (n != parents[n]) {
        parents[n] = parents[parents[n]];
        n = parents[n];
      }
      return n;
    };
    for (auto &[var, gs] : occurrences)
      if (gs.size() > 1) {
        int a = root(gs[0]);
        for (size_t i = 1; i < gs.size(); i++) {
          int b = root(gs[i]);
          if (a == b)
            return true;
          parents[b] = a;
        }
      }
    return false;
  }
  using Bindings = std::map<std::string, uint64_t>;
  using Lookup = std::unordered_map<uint64_t, std::vector<uint64_t>>;
  using Lookups = std::map<std::pair<size_t, std::string>, Lookup>;
  bool extend(size_t i, uint64_t row, Bindings &b) const {
    for (auto &[var, f] : groups[i].joins) {
      auto x = joinval(f, row);
      auto [it, added] = b.emplace(var, x);
      if (!added && it->second != x)
        return false;
    }
    return true;
  }
  bool passes_global(const std::vector<bool> &entered) const {
    for (const auto &f : global_filters)
      if (std::all_of(f.dependencies.begin(), f.dependencies.end(),
                      [&](size_t g) { return entered[g]; }) &&
          !truth(f.test.f(0)))
        return false;
    return true;
  }
  bool witness(std::vector<bool> &visited, const Bindings &b,
               Lookups &indices) {
    size_t pick = groups.size();
    const std::vector<uint64_t> *choices = nullptr;
    size_t best = SIZE_MAX;
    for (size_t i = 0; i < groups.size(); i++)
      if (!visited[i]) {
        const std::vector<uint64_t> *rows = nullptr;
        size_t count = groups[i].candidates.size();
        for (const auto &[var, f] : groups[i].joins)
          if (auto it = b.find(var);
              it != b.end() && !groups[i].candidates.spilled()) {
            auto [entry, fresh] = indices.try_emplace({i, var});
            if (fresh) {
              const auto field = f;
              auto &lookup = entry->second;
              groups[i].candidates.each(
                  [&](auto r) { lookup[joinval(field, r)].push_back(r); });
            }
            auto hit = entry->second.find(it->second);
            if (hit == entry->second.end())
              return false;
            if (hit->second.size() < count) {
              rows = &hit->second;
              count = rows->size();
            }
          }
        if (count < best) {
          best = count;
          choices = rows;
          pick = i;
        }
      }
    if (pick == groups.size())
      return true;
    visited[pick] = true;
    auto consistent = [&](uint64_t row) {
      auto next = b;
      current_rows[pick] = row;
      return extend(pick, row, next) && passes_global(visited) &&
             witness(visited, next, indices);
    };
    bool found = choices
                     ? std::any_of(choices->begin(), choices->end(), consistent)
                     : groups[pick].candidates.any(consistent);
    visited[pick] = false;
    return found;
  }
  template <class F> void each_join(F emit) {
    if (!reduce())
      return;
    if (groups.size() == 1) {
      const std::vector<bool> visited{true};
      groups.front().candidates.each([&](uint64_t row) {
        current_rows.front() = row;
        if (passes_global(visited))
          emit();
      });
      return;
    }
    Lookups lookups;
    std::vector<bool> visited(groups.size());
    std::function<void(const Bindings &, size_t)> walk =
        [&](const Bindings &bindings, size_t remaining) {
          if (!remaining) {
            emit();
            return;
          }
          size_t selected = groups.size(), best = SIZE_MAX;
          const std::vector<uint64_t> *rows = nullptr;
          for (size_t i = 0; i < groups.size(); ++i) {
            if (visited[i])
              continue;
            auto &g = groups[i];
            auto count = g.candidates.size();
            const std::vector<uint64_t> *choices = nullptr;
            if (!g.candidates.spilled())
              for (const auto &[name, field] : g.joins) {
                auto found = bindings.find(name);
                if (found == bindings.end())
                  continue;
                auto [indexed, fresh] = lookups.try_emplace({i, name});
                if (fresh) {
                  auto &lookup = indexed->second;
                  const auto scan_field = field;
                  g.candidates.each([&](uint64_t row) {
                    lookup[joinval(scan_field, row)].push_back(row);
                  });
                }
                auto hit = indexed->second.find(found->second);
                if (hit == indexed->second.end())
                  return;
                if (hit->second.size() <= count) {
                  count = hit->second.size();
                  choices = &hit->second;
                }
              }
            if (count < best) {
              selected = i;
              best = count;
              rows = choices;
            }
          }
          visited[selected] = true;
          auto run = [&](uint64_t row) {
            current_rows[selected] = row;
            auto next = bindings;
            if (extend(selected, row, next) && passes_global(visited))
              walk(next, remaining - 1);
          };
          if (rows)
            for (auto row : *rows)
              run(row);
          else
            groups[selected].candidates.each(run);
          visited[selected] = false;
        };
    walk({}, groups.size());
  }
  static std::string print(Val v) {
    if (v.k == Nil)
      return "nil";
    if (v.k == Int)
      return std::to_string(v.i);
    if (v.k == Double) {
      if (std::isinf(v.d))
        return v.d < 0 ? "##-Inf" : "##Inf";
      if (std::isnan(v.d))
        return "##NaN";
      std::ostringstream os;
      os << std::setprecision(std::numeric_limits<double>::max_digits10) << v.d;
      auto text = os.str();
      if (text.find_first_of(".eE") == std::string::npos)
        text += ".0";
      return text;
    }
    if (v.k == Key)
      return std::string(v.s);
    if (v.k == Pair) {
      const auto [first, second] = pair_values(v);
      return "[" + std::to_string(first) + " " + std::to_string(second) + "]";
    }
    if (v.k == Bool)
      return v.i ? "true" : "false";
    require(v.k == String, "Unexpected aggregate output type");
    std::string s = "\"";
    const char *hex = "0123456789abcdef";
    for (unsigned char c : v.s) {
      if (c == '"' || c == '\\') {
        s += '\\';
        s += char(c);
      } else if (c < 32 || c == 127) {
        s += "\\u00";
        s += hex[c >> 4];
        s += hex[c & 15];
      } else
        s += char(c);
    }
    s += '"';
    return s;
  }

  bool ordered_predicate(const Expr &expr) const {
    if (expr.type != 'c')
      return std::string("vnisdkb").find(expr.type) != std::string::npos;
    if (expr.text == "like" || expr.text == "not-like")
      return expr.args.size() == 2 && expr.args[0].type == 'v' &&
             expr.args[1].type == 's' &&
             bound_field(expr.args[0].text).field.type() == 's';
    if (expr.text == "in" || expr.text == "not-in")
      return expr.args.size() == 2 && expr.args[0].type == 'v' &&
             expr.args[1].type == 'l';
    if (expr.text == "missing?")
      return expr.args.size() == 3 && expr.args[0].type == '$' &&
             expr.args[1].type == 'v' && expr.args[2].type == 'k';
    return (expr.text == "and" || expr.text == "or" || expr.text == "not" ||
            expr.text == "=" || expr.text == "not=" || expr.text == "<" ||
            expr.text == "<=" || expr.text == ">" || expr.text == ">=") &&
           std::all_of(expr.args.begin(), expr.args.end(),
                       [&](const Expr &arg) { return ordered_predicate(arg); });
  }

  bool ordered_shape() const {
    if (groups.size() < 2 || groups.size() > 16 || minima.empty() || minima.size() > 16 ||
        !functions.empty() || !negatives.empty() || !with.empty() ||
        !having.empty() || limit || offset || !sorting.empty())
      return false;
    if (!std::all_of(predicates.begin(), predicates.end(),
                     [&](const Expr &e) { return ordered_predicate(e); }))
      return false;
    for (const auto &g : groups) {
      if (g.inline_rows || g.joins.empty() || g.hi < g.lo)
        return false;
      for (const auto &[_, f] : g.joins)
        if (!f.entity() && (!f.col || f.col->type != 'r' || f.optional ||
                            f.shift || f.computed || f.relation_type))
          return false;
    }
    std::vector<bool> reachable(groups.size());
    reachable[0] = true;
    for (size_t pass = 0; pass < groups.size(); ++pass)
      for (const auto &[_, owners] : occurrences)
        if (std::any_of(owners.begin(), owners.end(),
                        [&](auto i) { return reachable[i]; }))
          for (auto i : owners)
            reachable[i] = true;
    return std::all_of(reachable.begin(), reachable.end(),
                       [](bool value) { return value; });
  }

  bool ordered_local(const Group &g, uint64_t id) const {
    if (id < g.lo || id > g.hi)
      return false;
    for (const auto *c : g.required)
      if (!c->has(id))
        return false;
    for (const auto &[c, value] : g.literals)
      if (order(cell(db, c, id), constant(value)))
        return false;
    for (const auto &[left, right] : g.repeated)
      if (order(field(db, left, id), field(db, right, id)))
        return false;
    return std::all_of(g.compiled.begin(), g.compiled.end(),
                       [&](const Test &t) { return truth(t.f(id)); });
  }

  struct OrderedWork {
    static constexpr size_t row_limit = 4096, seek_limit = 256;
    size_t roots = 0, rows = 0, seeks = 0, witnesses = 0;
    const char *stop = nullptr;
    bool row() {
      if (rows == row_limit) {
        stop = "row-budget";
        return false;
      }
      ++rows;
      return true;
    }
    bool seek() {
      if (seeks == seek_limit) {
        stop = "seek-budget";
        return false;
      }
      ++seeks;
      return true;
    }
  };

  struct OrderedStep {
    size_t group = 0;
    uint64_t start = 0, size = 0;
    std::optional<OrderedMinFiles::Posting> posting;
    uint64_t row(uint64_t i) const {
      return posting ? posting->at(static_cast<uint32_t>(i)) : start + i;
    }
  };

  std::optional<OrderedStep> ordered_step(const std::vector<bool> &visited,
                                         const Bindings &bindings,
                                         OrderedWork &work) {
    for (size_t i = 0; i < groups.size(); ++i)
      if (!visited[i])
        if (auto it = bindings.find(groups[i].entity); it != bindings.end())
          return OrderedStep{i, it->second, 1, {}};
    std::optional<OrderedStep> best;
    for (size_t i = 0; i < groups.size(); ++i) {
      if (visited[i])
        continue;
      const auto &g = groups[i];
      const auto width = g.hi - g.lo + 1;
      for (const auto &[var, f] : g.joins) {
        auto bound = bindings.find(var);
        if (bound == bindings.end())
          continue;
        if (width <= 64) {
          if (!best || width < best->size)
            best = OrderedStep{i, g.lo, width, {}};
        } else {
          if (!work.seek())
            return std::nullopt;
          if (auto rows = db.ordered_minima.posting(*f.col, bound->second)) {
            if (!rows->size)
              return OrderedStep{i, 0, 0, rows};
            if (!best || rows->size < best->size)
              best = OrderedStep{i, 0, rows->size, rows};
          }
        }
      }
    }
    return best;
  }

  bool ordered_witness(std::vector<bool> &visited, const Bindings &bindings,
                       size_t remaining, OrderedWork &work) {
    if (!remaining)
      return true;
    auto step = ordered_step(visited, bindings, work);
    if (!step) {
      if (!work.stop)
        work.stop = "no-witness-access";
      return false;
    }
    const auto i = step->group;
    visited[i] = true;
    bool found = false;
    for (uint64_t pos = 0; pos < step->size && !work.stop; ++pos) {
      if (!work.row())
        break;
      const auto row = step->row(pos);
      if (!ordered_local(groups[i], row))
        continue;
      auto next = bindings;
      current_rows[i] = row;
      if (extend(i, row, next) && passes_global(visited) &&
          ordered_witness(visited, next, remaining - 1, work)) {
        found = true;
        break;
      }
    }
    visited[i] = false;
    return found;
  }

  std::optional<std::string> ordered_minimum() {
    if (!db.ordered_minima.enabled())
      return std::nullopt;
    OrderedWork work;
    auto trace = [&](const char *reason) {
      if (std::getenv("DATALEVIN_JOLT_ORDERED_MIN_TRACE"))
        std::fprintf(stderr,
                     "JOLT-ORDERED-MIN %s roots=%zu rows=%zu seeks=%zu witnesses=%zu\n",
                     reason, work.roots, work.rows, work.seeks, work.witnesses);
    };
    auto fallback = [&](const char *reason) -> std::optional<std::string> {
      trace(reason);
      return std::nullopt;
    };
    if (!ordered_shape())
      return fallback("shape");
    std::vector<std::pair<size_t, std::vector<uint64_t>>> paths;
    for (const auto &m : minima) {
      const auto i = occurrences.at(m.var).front();
      const auto *c = groups[i].vars.at(m.var).col;
      if (!c || (c->type != 's' && c->type != 'l'))
        return fallback("value-order");
      auto rows = db.ordered_minima.prefix(*c, minimum_order(db, c));
      if (!rows)
        return fallback("no-prefix");
      paths.emplace_back(i, std::move(*rows));
    }
    std::string result = "([";
    for (size_t n = 0; n < paths.size(); ++n) {
      const auto &[i, rows] = paths[n];
      const auto &g = groups[i];
      const auto &column = g.vars.at(minima[n].var);
      std::vector<bool> visited(groups.size());
      visited[i] = true;
      bool found = false;
      // Share the work budget across the independent projected minima.
      for (const auto id : rows) {
        if (!work.row())
          break;
        ++work.roots;
        if (!ordered_local(g, id))
          continue;
        Bindings bindings;
        current_rows[i] = id;
        if (extend(i, id, bindings) && passes_global(visited) &&
            ordered_witness(visited, bindings, groups.size() - 1, work)) {
          if (n)
            result += ' ';
          result += print(field(db, column, id));
          found = true;
          ++work.witnesses;
          break;
        }
        if (work.stop)
          break;
      }
      if (!found)
        return fallback(work.stop ? work.stop : "prefix-exhausted");
    }
    trace("found");
    return result + "])";
  }

  std::string execute() {
    if (auto ordered = ordered_minimum())
      return *ordered;
    if (!reduce())
      return "()";
    bool cycle = cyclic() || !global_filters.empty();
    Lookups lookups;
    std::string row = "([";
    for (auto &m : minima) {
      auto gi = occurrences.at(m.var).front();
      auto &g = groups[gi];
      auto f = g.vars.at(m.var);
      auto val = [&](auto id) { return field(db, f, id); };
      auto skip = [&](Val x) {
        return m.op == "datalevin-bench.core/sql-min" && x.k == Key &&
               x.s == ":datalevin-bench.core/sql-null";
      };
      Val best;
      bool found = false, exists = !cycle;
      if (!cycle) {
        g.candidates.each([&](auto id) {
          auto x = val(id);
          if (!skip(x) && (!found || order(x, best) < 0)) {
            best = x;
            found = true;
          }
        });
      } else if (g.candidates.spilled()) {
        // Sorting a spilled group would rebuild its entire candidate buffer.
        // Seek witnesses only for values that can still improve this minimum.
        std::vector<bool> visited(groups.size());
        visited[gi] = true;
        g.candidates.each([&](auto id) {
          auto x = val(id);
          if (exists && (skip(x) || (found && order(x, best) >= 0)))
            return;
          Bindings bindings;
          extend(gi, id, bindings);
          current_rows[gi] = id;
          if (passes_global(visited) && witness(visited, bindings, lookups)) {
            exists = true;
            if (!skip(x)) {
              best = x;
              found = true;
            }
          }
        });
      } else {
        std::vector<uint64_t> sorted;
        sorted.reserve(g.candidates.size());
        g.candidates.each([&](auto id) { sorted.push_back(id); });
        std::sort(sorted.begin(), sorted.end(), [&](auto a, auto b) {
          auto x = val(a), y = val(b);
          if (skip(x) != skip(y))
            return !skip(x);
          return order(x, y) < 0;
        });
        std::vector<bool> visited(groups.size());
        visited[gi] = true;
        for (auto id : sorted) {
          Bindings b;
          extend(gi, id, b);
          current_rows[gi] = id;
          if (passes_global(visited) && witness(visited, b, lookups)) {
            auto x = val(id);
            exists = true;
            if (!skip(x))
              best = x;
            break;
          }
        }
      }
      if (!exists)
        return "()";
      if (row.size() > 2)
        row += ' ';
      row += print(best);
    }
    return row + "])";
  }
};
#include "stats_count.hpp"
#include "analytic.hpp"

thread_local std::string result;
} // namespace
extern "C" void *dtlv_bulk_open(const char *path) {
  try {
    return new Store(path);
  } catch (const std::exception &e) {
    result = e.what();
    return nullptr;
  }
}
extern "C" const char *dtlv_bulk_error() { return result.c_str(); }
extern "C" void dtlv_bulk_close(void *ptr) { delete static_cast<Store *>(ptr); }
extern "C" const char *dtlv_bulk_query(void *ptr, const char *wire) {
  try {
    require(ptr != nullptr, "Closed bulk snapshot");
    auto &store = *static_cast<Store *>(ptr);
    constexpr std::string_view count_prefix = "COUNT\n";
    if (std::string_view(wire) == "PREPARE-ORDERED-MIN\n") {
      result = prepare_ordered_minima(store);
    } else if (std::string_view(wire).substr(0, count_prefix.size()) == count_prefix) {
      result = std::to_string(stats_count(store, wire + count_prefix.size()));
    } else {
      Plan plan(store, wire);
      result = plan.projection.empty() ? plan.execute() : execute_analytic(plan);
    }
  } catch (const std::exception &e) {
    result = "!" + std::string(e.what());
  }
  return result.c_str();
}

#ifdef DTLV_TRANSACTIONAL
#include "transactional_count.hpp"
extern "C" void *dtlv_bulk_open_txn_snapshot(MDB_txn *txn, MDB_dbi dbi,
                                               const char *groups,
                                               const char *snapshot_identity) {
  try {
    auto store = std::make_unique<Store>();
    std::istringstream ids(groups);
    std::string group;
    std::ostringstream identity;
    identity << (snapshot_identity ? snapshot_identity : "")
             << "|dbi=" << static_cast<uint32_t>(dbi)
             << "|txn=" << static_cast<uint64_t>(mdb_txn_id(txn));
    bool stable_environment = false;
    const char *env_path = nullptr;
    auto *env = mdb_txn_env(txn);
    bool has_path = env && mdb_env_get_path(env, &env_path) == 0 && env_path;
    if (has_path)
      identity << "|env=" << env_path;
    mdb_filehandle_t env_fd;
    if (env && mdb_env_get_fd(env, &env_fd) == 0) {
      struct stat info{};
      if (::fstat(env_fd, &info) == 0) {
        stable_environment = has_path;
#if defined(__APPLE__)
        const auto mtime_sec = info.st_mtimespec.tv_sec;
        const auto mtime_nsec = info.st_mtimespec.tv_nsec;
#else
        const auto mtime_sec = info.st_mtim.tv_sec;
        const auto mtime_nsec = info.st_mtim.tv_nsec;
#endif
        identity << "|file=" << static_cast<uint64_t>(info.st_dev) << ':'
                 << static_cast<uint64_t>(info.st_ino) << ':'
                 << static_cast<uint64_t>(info.st_size) << ':'
                 << static_cast<int64_t>(mtime_sec) << ':'
                 << static_cast<int64_t>(mtime_nsec);
    }
    }
    const std::string snapshot = stable_environment ? identity.str() : "";
    auto add_group = [&](const std::string &prefix) {
      store->add(BlobSource([txn, dbi, prefix](std::string_view name) {
        std::string key = prefix + std::string(name);
        MDB_val k{key.size(), key.data()}, v{};
        int rc = mdb_get(txn, dbi, &k, &v);
        require(rc == 0, "Cannot borrow column " + std::string(name) + ": " +
                             mdb_strerror(rc));
        return std::string_view(static_cast<const char *>(v.mv_data), v.mv_size);
      }, snapshot_column_identity(stable_environment, snapshot, prefix)));
    };
    if (!*groups)
      add_group("column/");
    while (ids >> group) {
      require(group.find_first_not_of("0123456789") == std::string::npos,
              "Invalid column group");
      add_group("column/" + group + "/");
    }
    return store.release();
  } catch (const std::exception &e) {
    result = e.what();
    return nullptr;
  }
}
// Preserve the original native ABI for existing callers.
extern "C" void *dtlv_bulk_open_txn(MDB_txn *txn, MDB_dbi dbi,
                                      const char *groups) {
  return dtlv_bulk_open_txn_snapshot(txn, dbi, groups, "");
}

extern "C" const char *dtlv_bulk_summary(void *ptr) {
  try {
    const auto &store = *static_cast<Store *>(ptr);
    uint64_t facts = 0, highest = 0;
    std::string schema = "{", counts = "{";
    for (const auto &[name, c] : store.columns) {
      uint64_t occupied = 0;
      for (size_t i = 0; i < c->present.size; ++i)
        occupied += std::popcount(static_cast<unsigned char>(c->present.data[i]));
      require(occupied == c->count, "Invalid occupancy count in " + name);
      if (c->count && (c->hi - c->lo + 1) % 8) {
        const auto used = (c->hi - c->lo + 1) % 8;
        require((static_cast<unsigned char>(c->present.data[c->present.size - 1]) >> used) == 0,
                "Invalid occupancy tail in " + name);
      }
      facts += occupied;
      if (occupied)
        counts += name + " " + std::to_string(occupied) + " ";
      highest = std::max(highest, c->hi);
      schema += name + " ";
      switch (c->type) {
      case 's': schema += ":db.type/string "; break;
      case 'l': schema += ":db.type/long "; break;
      case 'r': schema += ":db.type/ref "; break;
      case 'd': schema += ":db.type/double "; break;
      case 't': schema += ":db.type/tuple "; break;
      default: throw std::runtime_error("Invalid transactional column type");
      }
    }
    result = "{:facts " + std::to_string(facts) + " :high-id " +
             std::to_string(highest) + " :schema " + schema + "} :attributes " + counts + "}}";
  } catch (const std::exception &e) {
    result = "!" + std::string(e.what());
  }
  return result.c_str();
}

extern "C" int dtlv_bulk_check_key(void *ptr, const char *attribute,
                                      const char *first, const char *second,
                                      int unique) {
  try {
    const auto &store = *static_cast<Store *>(ptr);
    const auto *key = store.raw_col(attribute);
    const bool derived = *first != 0;
    std::vector<std::pair<int64_t, int64_t>> values;
    if (unique)
      values.reserve(key->count);
    if (derived) {
      const auto *a = store.raw_col(first);
      const auto *b = store.raw_col(second);
      require(key->type == 't' && (a->type == 'l' || a->type == 'r') &&
                  (b->type == 'l' || b->type == 'r'), "Invalid derived pair schema");
      const Column *shorter = a->count <= b->count ? a : b;
      uint64_t complete = 0;
      for (uint64_t e = shorter->lo; shorter->count && e <= shorter->hi; ++e)
        if (a->has(e) && b->has(e)) {
          require(key->has(e), "Missing derived pair in " + key->name);
          ++complete;
        }
      require(complete == key->count, "Extra derived pair in " + key->name);
      for (uint64_t e = key->lo; key->count && e <= key->hi; ++e)
        if (key->has(e)) {
          const auto value = pair_values(cell(store, key, e));
          require(a->has(e) && b->has(e) &&
                      value.first == static_cast<int64_t>(a->raw(e)) &&
                      value.second == static_cast<int64_t>(b->raw(e)),
                  "Derived pair differs from source fields in " + key->name);
          if (unique)
            values.push_back(value);
        }
    } else if (unique) {
      require(key->type == 'l' || key->type == 'r', "Unsupported unique column type");
      for (uint64_t e = key->lo; key->count && e <= key->hi; ++e)
        if (key->has(e))
          values.emplace_back(static_cast<int64_t>(key->raw(e)), 0);
    }
    std::sort(values.begin(), values.end());
    require(std::adjacent_find(values.begin(), values.end()) == values.end(),
            "Duplicate unique value in " + key->name);
    return 0;
  } catch (const std::exception &e) {
    result = e.what();
    return 1;
  }
}

extern "C" const char *dtlv_bulk_key_owner(void *ptr, const char *attribute,
                                            int64_t first, int64_t second) {
  try {
    const auto &store = *static_cast<Store *>(ptr);
    const auto *key = store.raw_col(attribute);
    result = "nil";
    for (uint64_t e = key->lo; key->count && e <= key->hi; ++e)
      if (key->has(e) &&
          (key->type == 't' ? pair_values(cell(store, key, e)) == std::pair{first, second}
                            : static_cast<int64_t>(key->raw(e)) == first)) {
        result = std::to_string(e);
        break;
      }
  } catch (const std::exception &e) {
    result = "!" + std::string(e.what());
  }
  return result.c_str();
}

static std::string entity_edn(const Store &store, uint64_t eid) {
  std::string row = "{";
  for (const auto &[name, c] : store.columns)
    if (c->has(eid))
      row += name + " #{" + Plan::print(cell(store, c.get(), eid)) + "} ";
  return row + "}";
}

extern "C" const char *dtlv_bulk_entity(void *ptr, uint64_t eid) {
  try {
    result = entity_edn(*static_cast<Store *>(ptr), eid);
  } catch (const std::exception &e) {
    result = "!" + std::string(e.what());
  }
  return result.c_str();
}

extern "C" const char *dtlv_bulk_scan(void *ptr, const char *attribute,
                                         uint64_t after, uint32_t limit) {
  try {
    const auto &store = *static_cast<Store *>(ptr);
    result = "[";
    const auto entry = store.columns.find(attribute);
    if (entry != store.columns.end() && entry->second->count &&
        after < entry->second->hi) {
      const Column *c = entry->second.get();
      for (auto e = std::max(after + 1, c->lo); e <= c->hi && limit; ++e)
        if (c->has(e)) {
          result += "[" + std::to_string(e) + " " + Plan::print(cell(store, c, e)) +
                    "] ";
          --limit;
        }
    }
    result += "]";
  } catch (const std::exception &e) {
    result = "!" + std::string(e.what());
  }
  return result.c_str();
}

extern "C" const char *dtlv_bulk_entities(void *ptr) {
  try {
    const auto &store = *static_cast<Store *>(ptr);
    std::vector<std::pair<uint64_t, uint64_t>> extents;
    for (const auto &[name, c] : store.columns)
      if (c->count)
        extents.emplace_back(c->lo, c->hi);
    std::sort(extents.begin(), extents.end());
    std::vector<std::pair<uint64_t, uint64_t>> merged;
    for (auto extent : extents) {
      if (merged.empty() || merged.back().second + 1 < extent.first)
        merged.push_back(extent);
      else
        merged.back().second = std::max(merged.back().second, extent.second);
    }
    result = "{";
    for (auto [lower, upper] : merged)
      for (auto eid = lower; eid <= upper; ++eid) {
        auto row = entity_edn(store, eid);
        if (row.size() > 2)
          result += std::to_string(eid) + " " + row + " ";
      }
    result += "}";
  } catch (const std::exception &e) {
    result = "!" + std::string(e.what());
  }
  return result.c_str();
}

extern "C" int dtlv_bulk_write_file(MDB_txn *txn, MDB_dbi dbi,
                                      const char *name, const char *path) {
  try {
    Mapping input(path);
    std::string key = "column/" + std::string(name);
    MDB_val k{key.size(), key.data()};
    MDB_val v{input.size, const_cast<char *>(input.data)};
    int rc = mdb_put(txn, dbi, &k, &v, MDB_NOOVERWRITE);
    if (rc)
      result = mdb_strerror(rc);
    return rc;
  } catch (const std::exception &e) {
    result = e.what();
    return EIO;
  }
}
#endif
