// Exercise a frequent singleton whose packed reference range includes holes.
#include "query.cpp"
#include <cassert>

int main() {
  constexpr uint64_t base = 73, width = 65536;
  constexpr uint32_t key = 159;
  // Two occupied values in each zone force the coarse range to visit it.
  std::vector<uint32_t> values(width);
  for (size_t i = 0; i < width; ++i)
    values[i] = i % 4 == 1 ? key + 1 : key;
  std::vector<char> present(width / 8, static_cast<char>(0xff));
  present[100 / 8] = static_cast<char>(0xff ^ (1 << (100 % 8)));
  values[102] = key + RefDirectory::buckets;
  const BlobSource source([&](std::string_view name) {
    if (name == "0.v")
      return std::string_view(reinterpret_cast<const char *>(values.data()),
                              values.size() * sizeof(uint32_t));
    return std::string_view(present.data(), present.size());
  });
  const Column ref(source, 0, "ref", 'r', 4, base, base + width - 1, width - 1);
  assert(ref.raw(base + 100) == key);
  assert(!ref.has(base + 100));

  Store store;
  Plan plan(store, "I 1 vitem\nV i1\nA min vitem");
  Group group;
  group.lo = base + 3;
  group.hi = base + width - 3;
  group.required.push_back(&ref);
  group.joins.emplace("key", Field(&ref));
  group.candidates.set_extent(group.lo, group.hi, store.candidate_bytes);
  Plan::Domains domains;
  domains["key"].add(key);
  plan.filter(group, domains, true);

  std::vector<uint64_t> expected, actual;
  for (auto id = group.lo; id <= group.hi; ++id)
    if (ref.has(id) && ref.raw(id) == key)
      expected.push_back(id);
  group.candidates.each([&](uint64_t id) { actual.push_back(id); });
  assert(actual == expected);
}
