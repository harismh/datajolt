// Included next to Plan, so this reducer consumes its complete join witnesses.
struct Aggregation {
  std::string op, variable;
};
struct Accumulator {
  Val extreme;
  uint64_t n = 0;
  int64_t integer = 0;
  double sum = 0, compensation = 0;
  bool floating_sum = false;
  std::set<Val, ValueLess> distinct;

  void add(const std::string &op, Val x) {
    if (op == "count-distinct")
      distinct.insert(x);
    else if (op == "min" || op == "max") {
      if (!n || (op == "min" ? order(x, extreme) < 0 : order(x, extreme) > 0))
        extreme = x;
    } else if (op != "count") {
      require(numeric(x), "Aggregate requires a numeric value");
      if (x.k == Int && !floating_sum) {
        int64_t total;
        if (__builtin_add_overflow(integer, x.i, &total))
          throw std::runtime_error("Integer aggregate overflow");
        integer = total;
      } else {
        if (!floating_sum) {
          floating_sum = true;
          sum = static_cast<double>(integer);
        }
        double delta = floating(x) - compensation;
        double total = sum + delta;
        compensation = (total - sum) - delta;
        sum = total;
      }
    }
    ++n;
  }

  Val result(const std::string &op) const {
    if (op == "count")
      return num(n);
    if (op == "count-distinct")
      return num(distinct.size());
    if (op == "min" || op == "max")
      return extreme;
    if (op == "avg")
      return real((floating_sum ? sum : static_cast<double>(integer)) / n);
    return floating_sum ? real(sum) : num(integer);
  }
};

struct OutputGroup {
  std::vector<Accumulator> aggregates;
  std::set<Row, RowLess> seen;
  explicit OutputGroup(size_t n) : aggregates(n) {}
};

class AnalyticalOutput {
  Plan &plan;
  std::vector<std::string> grouping;
  std::vector<std::string> basis;
  std::vector<Aggregation> aggregates;
  std::map<Row, OutputGroup, RowLess> groups;
  std::vector<Field> group_fields, basis_fields, aggregate_fields;
  std::vector<size_t> group_owners, basis_owners, aggregate_owners;
  std::vector<Test> projections, having;
  std::map<std::string, size_t> slots;
  const Row *values = nullptr;
  bool unique_witness = false;

  static bool aggregate(std::string_view name) {
    return name == "sum" || name == "avg" || name == "count" ||
           name == "count-distinct" || name == "min" || name == "max";
  }
  Expr lower(Expr expression) {
    if (expression.type == 'c' && aggregate(expression.text)) {
      require(expression.args.size() == 1 && expression.args[0].type == 'v',
              "Aggregate requires one variable");
      const auto &name = expression.args[0].text;
      auto existing = std::find_if(aggregates.begin(), aggregates.end(),
                                  [&](const Aggregation &a) {
                                    return a.op == expression.text && a.variable == name;
                                  });
      size_t i = existing - aggregates.begin();
      if (existing == aggregates.end())
        aggregates.push_back({expression.text, name});
      Expr slot;
      slot.type = 'v';
      slot.text = "aggregate/" + std::to_string(i);
      return slot;
    }
    if (expression.type == 'v' &&
        std::find(grouping.begin(), grouping.end(), expression.text) == grouping.end())
      grouping.push_back(expression.text);
    for (auto &arg : expression.args)
      arg = lower(std::move(arg));
    return expression;
  }

  void bind_field(const std::string &name, std::vector<size_t> &owners,
                  std::vector<Field> &fields) const {
    auto found = plan.bound_field(name);
    owners.push_back(found.owner);
    fields.push_back(std::move(found.field));
  }

  bool proves_unique_witness() const {
    std::set<std::string> known(basis.begin(), basis.end());
    known.insert(grouping.begin(), grouping.end());
    std::vector<bool> seen(plan.groups.size());
    bool changed;
    do {
      changed = false;
      for (size_t i = 0; i < plan.groups.size(); ++i) {
        const auto &g = plan.groups[i];
        if (!seen[i] && known.count(g.entity)) {
          seen[i] = changed = true;
          for (const auto &[v, _] : g.vars)
            known.insert(v);
        }
      }
    } while (changed);
    return std::all_of(seen.begin(), seen.end(), [](bool x) { return x; });
  }

  Val value(size_t owner, const Field &f) const {
    return field(plan.db, f, plan.current_rows[owner]);
  }

public:
  explicit AnalyticalOutput(Plan &p) : plan(p) {}

  std::vector<Row> rows() {
    std::vector<Expr> projected, conditions;
    for (auto &expr : plan.projection)
      projected.push_back(lower(expr));
    for (auto &expr : plan.having)
      conditions.push_back(lower(expr));
    for (auto &v : grouping) {
      slots.emplace(v, slots.size());
      bind_field(v, group_owners, group_fields);
    }
    basis = plan.with;
    for (size_t i = 0; i < aggregates.size(); ++i) {
      const auto &a = aggregates[i];
      slots.emplace("aggregate/" + std::to_string(i), slots.size());
      bind_field(a.variable, aggregate_owners, aggregate_fields);
      basis.push_back(a.variable);
    }
    std::sort(basis.begin(), basis.end());
    basis.erase(std::unique(basis.begin(), basis.end()), basis.end());
    for (auto &v : basis)
      bind_field(v, basis_owners, basis_fields);
    unique_witness = proves_unique_witness();
    auto resolver = [&](const std::string &name) -> Test {
      auto i = slots.at(name);
      return {[this, i](auto) { return values->at(i); }};
    };
    for (const auto &expr : projected)
      projections.push_back(compile(plan.db, resolver, expr));
    for (const auto &expr : conditions)
      having.push_back(compile(plan.db, resolver, expr));
    Row key(group_fields.size()), witness(basis_fields.size());
    plan.each_join([&]() {
      for (size_t i = 0; i < key.size(); ++i)
        key[i] = value(group_owners[i], group_fields[i]);
      auto &group = groups.try_emplace(key, aggregates.size()).first->second;
      if (!aggregates.empty() && !unique_witness) {
        for (size_t i = 0; i < witness.size(); ++i)
          witness[i] = value(basis_owners[i], basis_fields[i]);
        if (!group.seen.insert(witness).second)
          return;
      }
      for (size_t i = 0; i < aggregates.size(); ++i)
        group.aggregates[i].add(aggregates[i].op,
                                value(aggregate_owners[i], aggregate_fields[i]));
    });

    std::vector<Row> output;
    for (const auto &[group_key, group] : groups) {
      Row row = group_key;
      for (size_t i = 0; i < aggregates.size(); ++i)
        row.push_back(group.aggregates[i].result(aggregates[i].op));
      values = &row;
      if (!std::all_of(having.begin(), having.end(),
                       [](const Test &test) { return truth(test.f(0)); }))
        continue;
      Row result;
      result.reserve(projections.size());
      for (auto &project : projections)
        result.push_back(project.f(0));
      output.push_back(std::move(result));
    }
    if (!plan.sorting.empty()) {
      for (auto [column, _] : plan.sorting)
        require(column < plan.projection.size(), "Order column is outside projection");
      std::stable_sort(output.begin(), output.end(), [&](const Row &a, const Row &b) {
        for (auto [column, desc] : plan.sorting) {
          auto c = order(a[column], b[column]);
          if (c)
            return desc ? c > 0 : c < 0;
        }
        return false;
      });
    }
    const auto skip = std::min(plan.offset, output.size());
    output.erase(output.begin(), output.begin() + skip);
    if (plan.limit && output.size() > *plan.limit)
      output.resize(*plan.limit);
    return output;
  }
};

std::string execute_analytic(Plan &plan) {
  auto rows = AnalyticalOutput(plan).rows();
  auto tuple = [](const Row &row) {
    std::string out = "[";
    for (auto v : row) {
      if (out.size() > 1)
        out += ' ';
      out += Plan::print(v);
    }
    return out + "]";
  };
  if (plan.output_shape == 's')
    return rows.empty() ? "nil" : Plan::print(rows.front().front());
  if (plan.output_shape == 't')
    return rows.empty() ? "nil" : tuple(rows.front());
  std::string out = "[";
  for (const auto &row : rows) {
    if (out.size() > 1)
      out += ' ';
    out += plan.output_shape == 'c' ? Plan::print(row.front()) : tuple(row);
  }
  return out + "]";
}
