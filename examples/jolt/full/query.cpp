// Read-only bulk operators for Jolt's parsed Datalog plan. The engine computes
// candidate domains, intersects shared variables, and verifies cyclic
// witnesses.
#include "candidate_rows.hpp"
#include "join_domain.hpp"
#include "ref_access.hpp"
#include <algorithm>
#include <cmath>
#include <cstring>
#include <iomanip>
#include <functional>
#include <limits>
#include <memory>
#include <numeric>
#include <optional>
#include <stdexcept>
#include <string>
#include <vector>
#include <set>
#include <sstream>
#include <unordered_map>
using namespace bulk;
namespace {
struct Store {
  const size_t candidate_bytes = candidate_budget();
  RefAccess references;
  Mapping strings;
  std::map<std::string, std::unique_ptr<Column>> columns;
  explicit Store(const fs::path &dir) : strings(dir / "strings.bin") {
    std::ifstream f(dir / "catalog.tsv");
    std::string line, version, trailing;
    uint64_t facts = 0, total = 0;
    require(bool(std::getline(f, line)), "Invalid bulk catalog");
    std::istringstream header(line);
    require(bool(header >> version >> facts) && !(header >> trailing),
            "Invalid bulk catalog");
    const bool mixed = version == v2_magic;
    require(mixed || version == v1_magic, "Invalid bulk catalog");
    int a = 0;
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
      require(!columns.count(name) &&
                  std::string(mixed ? "slrd" : "slr").find(type) != std::string::npos,
              "Invalid attribute");
      require(n <= facts - total, "Incomplete bulk catalog");
      columns[name] =
          std::make_unique<Column>(dir, a++, name, type, width, lo, hi, n);
      total += n;
    }
    require(f.eof() && total == facts && !columns.empty(),
            "Incomplete bulk catalog");
  }
  const Column *col(const std::string &name) const {
    auto it = columns.find(name);
    require(it != columns.end(), "Unknown bulk attribute " + name);
    return it->second.get();
  }
};
enum Kind { Nil, Int, String, Key, Bool, Double };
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
Val cell(const Store &store, const Column *c, uint64_t e) {
  if (!c || !c->has(e))
    return {};
  uint64_t raw = c->raw(e);
  if (c->type == 'd') {
    double value;
    std::memcpy(&value, &raw, sizeof(value));
    return real(value);
  }
  if (c->type != 's')
    return num(static_cast<int64_t>(raw));
  if (raw > store.strings.size || store.strings.size - raw < 4)
    throw std::runtime_error("Invalid string offset");
  const char *p = store.strings.data + raw;
  uint32_t n = be32(p);
  if (n > store.strings.size - raw - 4)
    throw std::runtime_error("Invalid string length");
  return {String, 0, {p + 4, n}};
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
      }
      return 0;
    };
    return rank(a.k) < rank(b.k) ? -1 : 1;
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
  case 'd':
    e.decimal = std::stod(e.text);
    require(!std::isnan(e.decimal), "NaN is unsupported in bulk expressions");
    break;
  case 'c':
  case 'l': {
    size_t n = 0;
    require(bool(in >> n) && n < 1000, "Invalid expression arity");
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
struct Field {
  const Column *col = nullptr;
  bool optional = false;
  Val fallback{};
  int64_t shift = 0;
};
struct Test {
  std::function<Val(uint64_t)> f;
};
struct Group {
  std::string entity;
  std::map<std::string, Field> vars;
  std::vector<const Column *> required;
  std::vector<std::pair<const Column *, Expr>> literals;
  std::vector<std::pair<Field, Field>> repeated;
  std::vector<Expr> filters;
  std::vector<Test> compiled;
  CandidateRows candidates;
  std::map<std::string, Field> joins;
  bool defer_unbound = false;
  uint64_t lo = 1, hi = INT64_MAX;
};
Val field(const Store &db, Field f, uint64_t e) {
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
  std::vector<Test> args;
  for (auto &a : e.args)
    args.push_back(compile(db, resolve, a));
  if (op == "and" || op == "or") {
    bool both = op == "and";
    return {[args, both](auto id) {
      Val value = both ? boolean(true) : Val{};
      for (auto &arg : args) {
        Val next = arg.f(id);
        if (truth(value) == both)
          value = next;
      }
      return value;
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
struct Plan {
  Store &db;
  std::vector<Group> groups;
  std::map<std::string, size_t> index;
  std::vector<Expr> predicates;
  std::vector<std::pair<std::string, Expr>> functions;
  std::vector<Minimum> minima;
  std::map<std::string, std::vector<size_t>> occurrences;
  std::vector<GlobalTest> global_filters;
  std::vector<uint64_t> current_rows;
  mutable std::unordered_map<std::string_view, uint64_t> string_keys;
  explicit Plan(Store &db, const std::string &text) : db(db) {
    std::istringstream lines(text);
    std::string line;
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
      } else
        throw std::runtime_error("Unknown instruction");
      std::string rest;
      require(!(in >> rest), "Trailing instruction data");
    }
    require(!minima.empty() && !groups.empty(), "Expected patterns and minima");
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
      } else
        throw std::runtime_error("Unsupported bulk function " + fn.text);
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
      auto resolver = [&](const std::string &name) -> Test {
        auto gi = occurrences.at(name).front();
        filter.dependencies.push_back(gi);
        auto f = groups[gi].vars.at(name);
        return {[this, gi, f](auto) { return field(this->db, f, current_rows[gi]); }};
      };
      filter.test = compile(db, resolver, *pred);
      global_filters.push_back(std::move(filter));
    }
    for (auto &[v, gs] : occurrences) {
      if (gs.size() <= 1)
        continue;
      std::optional<bool> strings;
      for (auto gi : gs) {
        auto &g = groups[gi];
        auto f = g.vars.at(v);
        require(!f.col || f.col->type == 'r' || f.col->type == 'l' ||
                    f.col->type == 's',
                "Bulk shared variable requires integer, string or reference values");
        const bool is_string = f.col && f.col->type == 's';
        require(!strings || *strings == is_string,
                "Incompatible types for a shared bulk variable");
        strings = is_string;
        require(!f.optional || (f.fallback.k == Int && f.fallback.i > 0),
                "Shared bulk optional references require a positive entity default");
        g.joins[v] = f;
      }
    }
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
    for (auto &g : groups)
      g.defer_unbound = g.hi >= g.lo && g.hi - g.lo + 1 >= 32 * zone_size &&
                        g.joins.size() == 1 && !g.joins.begin()->second.col &&
                        g.literals.empty() && g.repeated.empty() &&
                        std::all_of(g.filters.begin(), g.filters.end(),
                                    substring_disjunction);
  }
  uint64_t joinval(Field f, uint64_t e) const {
    if (!f.col)
      return e;
    if (f.optional && !f.col->has(e))
      return f.fallback.i;
    if (f.col->type == 's') {
      auto text = cell(db, f.col, e).s;
      return string_keys.try_emplace(text, string_keys.size() + 1).first->second;
    }
    return f.shift ? field(db, f, e).i : f.col->raw(e);
  }
  using Domains = std::map<std::string, Bits>;
  bool filter(Group &g, Domains &domains, bool first) {
    std::vector<std::pair<const Bits *, Field>> constraints;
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
    auto keep = [&](uint64_t id) {
      if (first)
        for (auto c : g.required)
          if (!c->has(id))
            return false;
      for (auto &[bits, f] : constraints)
        if (!bits->has(joinval(f, id)))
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
    size_t old = g.candidates.size();
    if (first) {
      auto visit = [&](uint64_t id) {
        if (keep(id))
          g.candidates.add(id);
      };
      const Bits *entity = nullptr;
      const Bits *domain = nullptr;
      const Column *ref = nullptr;
      const auto width = g.hi >= g.lo ? g.hi - g.lo + 1 : 0;
      for (const auto &[bits, field] : constraints) {
        if (!field.col &&
            (bits->count <= Bits::sparse_limit || bits->count <= width / 8))
          entity = bits;
        else if (!ref && field.col && field.col->type == 'r' &&
                 !field.optional && !field.shift && bits->narrow() && bits->count &&
                 bits->count <= Bits::sparse_limit) {
          domain = bits;
          ref = field.col;
        }
      }
      if (entity) {
        entity->visit(g.lo, g.hi, visit);
      } else if (ref && g.hi <= UINT32_MAX && ref->value_bytes == 4 &&
                 g.hi >= g.lo && g.hi - g.lo >= 32 * zone_size) {
        db.references.visit(*ref, g.lo, g.hi, domain->keys, visit);
      } else {
        for (auto id = g.lo; id <= g.hi; ++id)
          visit(id);
      }
    } else
      g.candidates.retain(keep);
    if (!first && old == g.candidates.size())
      return false;
    for (auto &[var, f] : g.joins) {
      Bits next;
      const auto field = f;
      g.candidates.each([&](auto id) { next.add(joinval(field, id)); });
      auto found = domains.find(var);
      if (found == domains.end() || next.count < found->second.count)
        domains[var] = std::move(next);
    }
    return true;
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
        if (!field.col)
          best = std::min<uint64_t>(best, count);
        else if (!field.optional && count <= Bits::sparse_limit)
          best = std::min(best, width / 32 + count);
      }
      if (g.defer_unbound && !domains.count(g.entity))
        return UINT64_MAX / 2 + width / 2;
      return best;
    };
    for (size_t pos = 0; pos < seq.size(); pos++) {
      auto chosen =
          std::min_element(seq.begin() + pos, seq.end(), [&](auto a, auto b) {
            return cost(groups[a]) < cost(groups[b]);
          });
      std::iter_swap(seq.begin() + pos, chosen);
      auto &g = groups[seq[pos]];
      filter(g, domains, true);
      if (g.candidates.empty())
        return false;
    }
    bool changed;
    do {
      changed = false;
      for (auto i : seq) {
        changed |= filter(groups[i], domains, false);
        if (groups[i].candidates.empty())
          return false;
      }
    } while (changed);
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
  std::string execute() {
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
    if (std::string_view(wire).substr(0, count_prefix.size()) == count_prefix) {
      result = std::to_string(stats_count(store, wire + count_prefix.size()));
    } else {
      Plan plan(store, wire);
      result = plan.execute();
    }
  } catch (const std::exception &e) {
    result = "!" + std::string(e.what());
  }
  return result.c_str();
}
