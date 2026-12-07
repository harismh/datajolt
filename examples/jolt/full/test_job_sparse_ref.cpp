// Check approximate and exact reference visits on clipped packed columns.
#include "query.cpp"
#include <cassert>

int main() {
  constexpr uint64_t base = 73, width = 65536;
  std::vector<uint32_t> values(width);
  for (size_t i = 0; i < width; ++i)
    values[i] = i % 2 ? 100 : 200;
  std::vector<char> present(width / 8, static_cast<char>(0xff));
  values[0] = 152;
  values[100] = 152;
  values[101] = 152;
  values[102] = 153;
  values[103] = 152 + RefDirectory::buckets;
  values[64000] = 152;
  values[109] = UINT32_MAX;
  values[110] = 1;
  values[111] = 90000001;
  present[101 / 8] = static_cast<char>(0xff ^ (1 << (101 % 8)));
  const BlobSource source([&](std::string_view name) {
    if (name == "0.v")
      return std::string_view(reinterpret_cast<const char *>(values.data()),
                              values.size() * sizeof(uint32_t));
    return std::string_view(present.data(), present.size());
  });
  const Column reference(source, 0, "ref", 'r', 4, base, base + width - 1,
                         width - 1);

  Store store;
  Plan plan(store, "I 1 vitem\nV i1\nA min vitem");
  Group group;
  group.lo = base + 3;
  group.hi = base + width - 2;
  group.required.push_back(&reference);
  group.joins.emplace("a", Field(&reference));
  group.joins.emplace("b", Field(&reference));
  group.candidates.set_extent(group.lo, group.hi, store.candidate_bytes);
  Plan::Domains domains;
  for (uint32_t key : {152, 153, 154, 155, 156})
    domains["a"].add(key);
  for (uint32_t key : {152, 154, 155, 156, 157, 158})
    domains["b"].add(key);
  plan.filter(group, domains, true);
  std::vector<uint64_t> matches;
  group.candidates.each([&](uint64_t id) { matches.push_back(id); });
  assert((matches == std::vector<uint64_t>{base + 100, base + 64000}));

  std::vector<char> gaps(width / 8, 0);
  for (const auto row : {100, 109, 110, 64000})
    gaps[row / 8] |= 1u << (row % 8);
  const BlobSource sparse_source([&](std::string_view name) {
    if (name == "0.v")
      return std::string_view(reinterpret_cast<const char *>(values.data()),
                              values.size() * sizeof(uint32_t));
    return std::string_view(gaps.data(), gaps.size());
  });
  const Column origin(sparse_source, 0, "shipment/origin", 'r', 4, base,
                      base + width - 1, 4);
  Group scattered;
  scattered.lo = group.lo;
  scattered.hi = group.hi;
  scattered.required.push_back(&origin);
  scattered.joins.emplace("target", Field(&origin));
  scattered.candidates.set_extent(scattered.lo, scattered.hi, store.candidate_bytes);
  Plan::Domains far_apart;
  for (uint32_t key : {1u, 152u, 90000000u, 100000000u, UINT32_MAX})
    far_apart["target"].add(key);
  plan.filter(scattered, far_apart, true);
  std::vector<uint64_t> distant_matches;
  scattered.candidates.each([&](uint64_t id) { distant_matches.push_back(id); });
  std::sort(distant_matches.begin(), distant_matches.end());
  assert((distant_matches ==
          std::vector<uint64_t>{base + 100, base + 109, base + 110, base + 64000}));

  ExactRefLimits limits;
  limits.min_column_rows = 1;
  RefAccess access(limits);
  std::vector<uint32_t> medium;
  for (uint32_t key = 152; key < 185; ++key)
    medium.push_back(key);
  std::vector<uint64_t> exact;
  size_t fallback = 0;
  access.visit(reference, group.lo, group.hi, medium,
               [&](uint64_t) { ++fallback; },
               [&](uint64_t id) { exact.push_back(id); });
  assert(fallback == 0);
  assert((exact == std::vector<uint64_t>{base + 100, base + 102, base + 64000}));

  limits.build_rows = 0;
  RefAccess fallback_access(limits);
  exact.clear();
  fallback_access.visit(reference, group.lo, group.hi, medium,
                        [&](uint64_t) { ++fallback; },
                        [&](uint64_t id) { exact.push_back(id); });
  assert(exact.empty());
  assert(fallback > matches.size());

  ExactRefLimits speculative_limits;
  speculative_limits.min_column_rows = 1;
  speculative_limits.build_rows = width;
  RefAccess speculative(speculative_limits);
  auto collect = [&](uint64_t id) { exact.push_back(id); };
  std::reverse(medium.begin(), medium.end());
  medium.push_back(medium.front());
  assert(!speculative.visit_exact(reference, group.lo, group.hi, medium,
                                  width - 1, collect));
  assert(exact.empty() && speculative.stats().build_rows == 0);
  assert(speculative.visit_exact(reference, group.lo, group.hi, medium,
                                 width, collect));
  assert((exact == std::vector<uint64_t>{base + 100, base + 102, base + 64000}));
  assert(speculative.stats().build_rows == width);

  exact.clear();
  assert(speculative.visit_exact(reference, base + 101, base + 104, medium,
                                 0, collect));
  assert((exact == std::vector<uint64_t>{base + 102}));
  assert(speculative.stats().build_rows == width);

  const Column second_ref(source, 0, "second", 'r', 4, base, base + width - 1,
                          width - 1);
  exact.clear();
  assert(!speculative.visit_exact(second_ref, group.lo, group.hi, medium,
                                  width, collect));
  assert(exact.empty() && speculative.stats().speculative_build_rows == width);
  speculative.visit(second_ref, group.lo, group.hi, medium,
                    [&](uint64_t) { assert(false); }, collect);
  assert((exact == std::vector<uint64_t>{base + 100, base + 102, base + 64000}));
  assert(speculative.stats().build_rows == 2 * width);

  const Column sparse("wide", 'r', {{base, uint64_t(UINT32_MAX) + 1}});
  assert(!speculative.visit_exact(sparse, sparse.lo, sparse.hi, medium,
                                  UINT64_MAX, collect));
}
