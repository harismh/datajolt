// Exercise the large-domain first scan without a full IMDb store.
#include "query.cpp"
#include <cassert>

namespace {
template <typename T>
std::vector<uint64_t> scan(T first, T last, Field field, Bits domain,
                           bool required, bool second_binding) {
  constexpr uint64_t base = uint64_t(UINT32_MAX) + 11;
  constexpr size_t width = 2048;
  std::vector<T> values(width, 900000);
  std::vector<char> presence(width / 8, static_cast<char>(0xff));
  values[3] = first;
  values[4] = first;
  values[width - 2] = last;
  // The missing value's backing bytes would pass the domain check.
  presence[0] = static_cast<char>(0xff ^ (1 << 4));
  const BlobSource source([&](std::string_view name) {
    if (name == "0.v")
      return std::string_view(reinterpret_cast<const char *>(values.data()),
                              values.size() * sizeof(T));
    return std::string_view(presence.data(), presence.size());
  });
  Column ref(source, 0, "ref", 'r', sizeof(T), base, base + width - 1,
             width - 1);
  field.col = &ref;

  Store store;
  Plan plan(store, "I 1 vitem\nV i1\nA min vitem");
  Group group;
  group.lo = base + 3;
  group.hi = base + width - 2;
  group.candidates.set_extent(group.lo, group.hi, store.candidate_bytes);
  if (required)
    group.required.push_back(&ref);
  group.joins.emplace("a", field);
  Plan::Domains domains;
  domains.emplace("a", std::move(domain));
  if (second_binding) {
    Bits other;
    for (uint32_t key = 1; key <= 5000; ++key)
      other.add(key);
    other.add(static_cast<uint64_t>(last));
    group.joins.emplace("b", field);
    domains.emplace("b", std::move(other));
  }
  plan.filter(group, domains, true);
  std::vector<uint64_t> rows;
  group.candidates.each([&](uint64_t id) { rows.push_back(id - base); });
  return rows;
}

Bits keys(uint64_t first, uint64_t last) {
  Bits domain;
  for (uint32_t key = 1; key <= 4500; ++key)
    domain.add(key);
  domain.add(first);
  domain.add(last);
  return domain;
}
} // namespace

int main() {
  constexpr uint32_t first = 65535, last = 65536;
  const auto both = std::vector<uint64_t>{3, 2046};
  assert(scan(first, last, Field{}, keys(first, last), true, false) == both);
  assert(scan(first, last, Field{}, keys(first, last), true, true) ==
         std::vector<uint64_t>{2046});

  Field optional;
  optional.optional = true;
  optional.fallback = num(42);
  assert(scan(first, last, optional, keys(first, last), false, false) ==
         (std::vector<uint64_t>{3, 4, 2046}));

  Field shifted;
  shifted.shift = 7;
  assert(scan(first, last, shifted, keys(first - 7, last - 7), true, false) ==
         both);

  assert(scan(uint64_t(first), uint64_t(last), Field{}, keys(first, last),
              true, false) == both);

  const uint64_t wide = uint64_t(UINT32_MAX) + 1;
  assert(scan(wide, wide + 1, Field{}, keys(wide, wide + 1), true, false) ==
         both);
}
