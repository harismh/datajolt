// Count an acyclic STATS conjunctive query without constructing result rows.
// Each factor is a cardinality-one entity group. A maximum-weight join tree
// carries grouped multiplicities over separators, including variables shared
// by three or more factors.
#pragma once
struct CountKeyHash {
  size_t operator()(const std::vector<int64_t> &key) const noexcept {
    size_t h = 0x9e3779b97f4a7c15ULL;
    for (auto x : key) {
      auto v = static_cast<uint64_t>(x);
      h ^= size_t(v + 0x9e3779b97f4a7c15ULL + (h << 6) + (h >> 2));
    }
    return h;
  }
};
using CountMessage =
    std::unordered_map<std::vector<int64_t>, uint64_t, CountKeyHash>;

inline constexpr uint64_t count_overflow = uint64_t(INT64_MAX) + 1;
inline uint64_t count_add(uint64_t a, uint64_t b) {
  if (a >= count_overflow || b >= count_overflow ||
      b > count_overflow - a)
    return count_overflow;
  return a + b;
}
inline uint64_t count_mul(uint64_t a, uint64_t b) {
  if (!a || !b)
    return 0;
  if (a >= count_overflow || b >= count_overflow ||
      b > count_overflow / a)
    return count_overflow;
  return a * b;
}

struct CountEdge {
  size_t left, right;
  std::vector<std::string> vars;
};

struct CountPlan {
  Store &db;
  std::vector<Group> groups;
  std::map<std::string, size_t> index;
  std::vector<Expr> predicates;
  std::map<std::string, std::vector<size_t>> occurrences;
  std::vector<CountEdge> edges;
  std::vector<std::vector<size_t>> adjacent;
  std::vector<uint64_t> lower, upper;

  explicit CountPlan(Store &db, const std::string &text) : db(db) {
    std::istringstream lines(text);
    std::string line;
    while (std::getline(lines, line)) {
      std::istringstream in(line);
      char op = 0;
      std::string name, attr;
      require(bool(in >> op), "Empty count instruction");
      if (op == 'P') {
        require(bool(in >> name >> attr) && name.size() > 1 && name.front() == 'v',
                "Expected count entity variable");
        name.erase(0, 1);
        if (!index.count(name)) {
          index[name] = groups.size();
          groups.emplace_back();
          groups.back().entity = name;
        }
        auto &g = groups[index.at(name)];
        auto c = db.col(attr);
        require(c->type == 'l' || c->type == 'r',
                "Count queries support only long and ref columns");
        g.required.push_back(c);
        g.vars.emplace(name, Field{});
        auto value = expression(in);
        if (value.type == 'v') {
          auto [it, added] = g.vars.emplace(value.text, Field{c});
          if (!added)
            g.repeated.push_back({it->second, Field{c}});
        } else if (value.type != '_')
          g.literals.emplace_back(c, std::move(value));
      } else if (op == 'E') {
        predicates.push_back(expression(in));
      } else {
        throw std::runtime_error("Unsupported count instruction");
      }
      std::string trailing;
      require(!(in >> trailing), "Trailing count instruction data");
    }
    require(!groups.empty(), "Count query requires patterns");

    for (const auto &pred : predicates) {
      require(pred.type == 'c' &&
                  (pred.text == "=" || pred.text == "<" || pred.text == "<=" ||
                   pred.text == ">" || pred.text == ">=") &&
                  pred.args.size() >= 2 &&
                  std::all_of(pred.args.begin(), pred.args.end(), [](const auto &arg) {
                    return arg.type == 'v' || arg.type == 'i';
                  }),
              "Unsupported count predicate");
      auto variables = pred.vars();
      auto group = std::find_if(groups.begin(), groups.end(), [&](const auto &g) {
        return std::all_of(variables.begin(), variables.end(),
                           [&](const auto &v) { return g.vars.count(v); });
      });
      require(group != groups.end(),
              "Count predicates require operands from one entity");
      group->filters.push_back(pred);
    }

    lower.resize(groups.size(), 0);
    upper.resize(groups.size(), uint64_t(INT64_MAX));
    for (size_t i = 0; i < groups.size(); i++) {
      auto &g = groups[i];
      for (const auto &p : g.filters)
        g.compiled.push_back(compile(db, g, p));
      for (auto &[var, field] : g.vars)
        occurrences[var].push_back(i);
      require(!g.required.empty(), "Count factor has no required columns");
      for (auto c : g.required) {
        if (!c->count) {
          lower[i] = 1;
          upper[i] = 0;
          break;
        }
        lower[i] = std::max(lower[i], c->lo);
        upper[i] = std::min(upper[i], c->hi);
      }
    }

    // Maximum-weight spanning forest over factor intersections. The running
    // intersection check below is the acyclicity condition for the hypergraph.
    std::vector<CountEdge> candidates;
    for (size_t a = 0; a < groups.size(); a++)
      for (size_t b = a + 1; b < groups.size(); b++) {
        CountEdge edge{a, b, {}};
        for (const auto &[var, _] : groups[a].vars)
          if (groups[b].vars.count(var))
            edge.vars.push_back(var);
        if (!edge.vars.empty()) {
          std::sort(edge.vars.begin(), edge.vars.end());
          candidates.push_back(std::move(edge));
        }
      }
    std::stable_sort(candidates.begin(), candidates.end(), [](const auto &a,
                                                               const auto &b) {
      if (a.vars.size() != b.vars.size())
        return a.vars.size() > b.vars.size();
      return std::pair{a.left, a.right} < std::pair{b.left, b.right};
    });
    std::vector<size_t> parent(groups.size());
    std::iota(parent.begin(), parent.end(), 0);
    std::function<size_t(size_t)> root = [&](size_t x) {
      return parent[x] == x ? x : parent[x] = root(parent[x]);
    };
    adjacent.resize(groups.size());
    for (auto &edge : candidates) {
      auto a = root(edge.left), b = root(edge.right);
      if (a == b)
        continue;
      parent[b] = a;
      auto i = edges.size();
      edges.push_back(std::move(edge));
      adjacent[edges.back().left].push_back(i);
      adjacent[edges.back().right].push_back(i);
    }

    for (const auto &[var, gs] : occurrences) {
      if (gs.size() < 2)
        continue;
      std::set<size_t> wanted(gs.begin(), gs.end());
      std::set<size_t> seen;
      std::vector<size_t> todo{gs.front()};
      while (!todo.empty()) {
        auto at = todo.back();
        todo.pop_back();
        if (!wanted.count(at) || !seen.insert(at).second)
          continue;
        for (auto ei : adjacent[at]) {
          const auto &edge = edges[ei];
          if (std::binary_search(edge.vars.begin(), edge.vars.end(), var))
            todo.push_back(edge.left == at ? edge.right : edge.left);
        }
      }
      require(seen == wanted,
              "Count query join variables do not have a running-intersection forest");
    }
  }

  // Resolve column names once for this factor. A separator key buffer can be
  // reused for every lookup because unordered_map owns its inserted keys.
  struct Separator {
    std::vector<const Column *> columns;
    std::vector<int64_t> key;

    void bind(const Group &group, const CountEdge &edge) {
      for (const auto &var : edge.vars)
        columns.push_back(group.vars.at(var).col);
      key.resize(columns.size());
    }

    const std::vector<int64_t> &read(uint64_t entity) {
      for (size_t i = 0; i < columns.size(); i++)
        key[i] = static_cast<int64_t>(columns[i] ? columns[i]->raw(entity) : entity);
      return key;
    }
  };

  template <class F> void each_present(const Column &c, F emit) const {
    if (!c.sparse_values.empty()) {
      for (const auto &row : c.sparse_values) emit(row.first);
      return;
    }
    if (!c.count || !c.present.size)
      return;
    const uint64_t domain = c.hi - c.lo + 1;
    for (uint64_t byte = 0; byte < c.present.size; byte++) {
      uint8_t bits = static_cast<uint8_t>(c.present.data[byte]);
      while (bits) {
        unsigned bit = static_cast<unsigned>(__builtin_ctz(bits));
        uint64_t offset = byte * 8 + bit;
        if (offset < domain)
          emit(c.lo + offset);
        bits &= static_cast<uint8_t>(bits - 1);
      }
    }
  }

  bool keep(const Group &g, uint64_t entity) const {
    for (auto c : g.required)
      if (!c->has(entity))
        return false;
    for (const auto &[c, literal] : g.literals)
      if (order(cell(db, c, entity), constant(literal)))
        return false;
    for (const auto &[a, b] : g.repeated)
      if (order(field(db, a, entity), field(db, b, entity)))
        return false;
    for (const auto &pred : g.compiled)
      if (!truth(pred.f(entity)))
        return false;
    return true;
  }

  struct Message {
    CountMessage values;
    uint64_t total = 0;
  };

  Message visit(size_t node, size_t parent, std::vector<bool> &seen) const {
    seen[node] = true;
    const auto &g = groups[node];
    Message out;
    struct Child {
      Separator separator;
      Message counts;
    };
    std::vector<Child> children;
    Separator parent_key;
    for (auto ei : adjacent[node]) {
      const auto &edge = edges[ei];
      size_t next = edge.left == node ? edge.right : edge.left;
      if (next == parent) {
        parent_key.bind(g, edge);
      } else {
        Child child;
        child.separator.bind(g, edge);
        child.counts = visit(next, node, seen);
        children.push_back(std::move(child));
      }
    }
    if (lower[node] > upper[node])
      return out;
    const Column *driver = *std::min_element(
        g.required.begin(), g.required.end(),
        [](auto a, auto b) { return a->count < b->count; });
    each_present(*driver, [&](uint64_t entity) {
      if (entity < lower[node] || entity > upper[node] || !keep(g, entity))
        return;
      uint64_t weight = 1;
      for (auto &child : children) {
        const auto &message = child.counts.values;
        auto hit = message.find(child.separator.read(entity));
        if (hit == message.end())
          return;
        weight = count_mul(weight, hit->second);
      }
      if (parent == groups.size()) {
        out.total = count_add(out.total, weight);
      } else {
        auto &value = out.values[parent_key.read(entity)];
        value = count_add(value, weight);
      }
    });
    return out;
  }

  uint64_t execute() const {
    uint64_t result = 1;
    std::vector<bool> seen(groups.size());
    for (size_t i = 0; i < groups.size(); i++) {
      if (seen[i])
        continue;
      auto component = visit(i, groups.size(), seen).total;
      result = count_mul(result, component);
      if (!result)
        return 0;
    }
    if (result > uint64_t(INT64_MAX))
      throw std::overflow_error("Count query exceeds signed 64-bit range");
    return result;
  }
};

inline uint64_t stats_count(Store &db, const std::string &wire) {
  return CountPlan(db, wire).execute();
}
