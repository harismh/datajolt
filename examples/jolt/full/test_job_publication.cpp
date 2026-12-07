// Focused checks for join-domain publication and bounded projection.
#include "query.cpp"
#include <cassert>

namespace {
constexpr uint64_t base = 1000;

Group spilled_rows(uint64_t count) {
  Group group;
  group.lo = base;
  group.hi = base + count - 1;
  group.candidates.set_extent(group.lo, group.hi, 1);
  for (uint64_t id = group.lo; id <= group.hi; ++id)
    group.candidates.add(id);
  assert(group.candidates.spilled());
  return group;
}

std::vector<uint64_t> ids(const CandidateRows &candidates) {
  std::vector<uint64_t> result;
  candidates.each([&](uint64_t id) { result.push_back(id); });
  return result;
}

void computed_projection_stops_at_domain_size() {
  Store store;
  Plan plan(store, "I 1 vitem\nV i1\nA min vitem");
  auto group = spilled_rows(100);
  size_t calls = 0;
  auto test = std::make_shared<Test>();
  test->f = [&](uint64_t id) {
    ++calls;
    if (id == base + 99)
      return num(999); // removed by the existing domain constraint
    return num(10 + (id - base) % 3);
  };
  Field computed;
  computed.computed = test;
  group.joins.emplace("v", computed);
  Plan::Domains domains;
  for (uint64_t key : {10, 11, 12})
    domains["v"].add(key);

  plan.filter(group, domains, false);

  assert(group.candidates.size() == 99);
  assert(domains.at("v").count == 3);
  // 100 membership checks plus only three projections; a full projection
  // would add another 99 calls.
  assert(calls == 103);
}

void subset_and_empty_domains() {
  Store store;
  Plan plan(store, "I 1 vitem\nV i1\nA min vitem");
  {
    auto group = spilled_rows(10);
    Field entity;
    group.joins.emplace("v", entity);
    Plan::Domains domains;
    for (uint64_t id = base; id < base + 10; ++id)
      if (id != base + 8 && id != base + 9)
        domains["v"].add(id);
    domains["v"].add(base + 100); // incoming key absent from every row
    plan.filter(group, domains, false);
    assert(ids(group.candidates) == (std::vector<uint64_t>{
        base, base + 1, base + 2, base + 3, base + 4, base + 5, base + 6, base + 7}));
    assert(domains.at("v").count == 8);
    assert(!domains.at("v").has(base + 100));
  }
  {
    auto group = spilled_rows(5);
    Field entity;
    group.joins.emplace("v", entity);
    Plan::Domains domains;
    domains["v"] = Bits{};
    plan.filter(group, domains, false);
    assert(group.candidates.empty());
    assert(domains.at("v").count == 0);
  }
}

void packed_reference_bound_projection() {
  std::vector<uint32_t> values(20);
  for (size_t i = 0; i < values.size(); ++i)
    values[i] = static_cast<uint32_t>(20 + i % 3);
  values.back() = 23; // rejected; survivors still contain every domain key
  std::vector<char> presence((values.size() + 7) / 8, static_cast<char>(0xff));
  const BlobSource source([&](std::string_view name) {
    if (name == "0.v")
      return std::string_view(reinterpret_cast<const char *>(values.data()),
                              values.size() * sizeof(uint32_t));
    return std::string_view(presence.data(), presence.size());
  });
  Column reference(source, 0, "ref", 'r', 4, base, base + values.size() - 1,
                   values.size());
  Store store;
  Plan plan(store, "I 1 vitem\nV i1\nA min vitem");
  auto group = spilled_rows(values.size());
  group.joins.emplace("v", Field(&reference));
  Plan::Domains domains;
  for (uint32_t key : {20, 21, 22})
    domains["v"].add(key);
  plan.filter(group, domains, false);
  assert(group.candidates.size() == values.size() - 1);
  assert(domains.at("v").count == 3);
}
} // namespace

int main() {
  computed_projection_stops_at_domain_size();
  subset_and_empty_domains();
  packed_reference_bound_projection();
}
