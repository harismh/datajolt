// C++17 representation checks for domain bounds that would require enormous
// column files to exercise through the bulk importer.
#include "candidate_rows.hpp"
#include "join_domain.hpp"
#include <cassert>

int main() {
  bulk::Bits bits;
  std::vector<uint32_t> seen;
  for (uint64_t x : {uint64_t(UINT32_MAX), uint64_t(0), uint64_t(65535),
                     uint64_t(65536), uint64_t(65537), uint64_t(65537)})
    bits.add(x);
  assert(bits.count == 5 && bits.has(UINT32_MAX) && !bits.has(UINT64_MAX));
  bits.visit(65535, 65536, [&](auto x) { seen.push_back(x); });
  assert((seen == std::vector<uint32_t>{65535, 65536}));
  for (uint32_t x = 0; x < 5000; ++x)
    bits.add(x);
  seen.clear();
  bits.visit(UINT32_MAX - 1, UINT64_MAX, [&](auto x) { seen.push_back(x); });
  assert((seen == std::vector<uint32_t>{UINT32_MAX}));
  bool rejected = false;
  try {
    bits.add(uint64_t(UINT32_MAX) + 1);
  } catch (const std::runtime_error &) {
    rejected = true;
  }
  assert(rejected);

  for (uint64_t span :
       {uint64_t(100), uint64_t(UINT32_MAX), uint64_t(UINT32_MAX) + 1}) {
    bulk::CandidateRows rows;
    const uint64_t lo = uint64_t(UINT32_MAX) + 200;
    rows.set_extent(lo, lo + span);
    rows.add(lo);
    rows.add(lo + span);
    assert(rows.size() == 2 && rows.at(1) == lo + span);
    rows.retain([&](auto id) { return id == lo + span; });
    rows.each([&](auto id) { assert(id == lo + span); });
    assert(rows.size() == 1);
  }
  for (uint64_t span : {uint64_t(UINT32_MAX), uint64_t(UINT32_MAX) + 1}) {
    bulk::CandidateRows rows;
    const uint64_t base = 1ull << 35;
    rows.set_extent(base, base + span, 16);
    for (uint64_t i = 0; i < 10301; ++i)
      rows.add(base + i);
    rows.add(base + span);
    assert(rows.spilled() && rows.at(10301) == base + span);
    rows.retain([&](uint64_t e) { return (e - base) % 3 == 1; });
    std::vector<uint64_t> actual, expected;
    rows.each([&](auto e) { actual.push_back(e); });
    for (uint64_t i = 0; i < 10301; ++i)
      if (i % 3 == 1)
        expected.push_back(base + i);
    if (span % 3 == 1)
      expected.push_back(base + span);
    assert(actual == expected);
    rows.add(base);
    assert(rows.at(rows.size() - 1) == base);
    rows.retain([](uint64_t) { return false; });
    assert(rows.empty());
  }
}
