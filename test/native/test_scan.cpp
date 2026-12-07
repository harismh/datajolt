// Load beside either experimental library and call from the Jolt REPL.
#include "reference_region.hpp"
#include <array>
#include <random>
#include <thread>

namespace {
int check(uint32_t seed) {
  const std::array<uint32_t, 7> members{0, 63, 64, 65535, 65536, 131071, UINT32_MAX};
  bulk::Bits domain;
  for (auto k : members) domain.add(k);
  std::mt19937_64 rnd(seed);
  int checked = 0;
  for (unsigned width = 1; width <= 64; ++width) {
    std::array<char, 1 + 64 * sizeof(uint32_t)> storage;
    char *values = storage.data() + 1;  // Deliberately unaligned.
    std::array<uint32_t, 64> keys;
    for (unsigned i = 0; i < width; ++i) {
      keys[i] = i % 3 ? members[rnd() % members.size()] : static_cast<uint32_t>(rnd());
      std::memcpy(values + i * sizeof(uint32_t), &keys[i], sizeof(uint32_t));
    }
    const auto tail = bulk::packed_low_bits(width);
    const std::array<uint64_t, 4> masks{0, tail, rnd() & tail, uint64_t(1) << (width - 1)};
    const std::array<int64_t, 4> modes{-1, 0, 65536, UINT32_MAX};
    for (auto present : masks) for (auto singleton : modes) {
      uint64_t expected = 0;
      for (unsigned i = 0; i < width; ++i) {
        bool member = singleton >= 0 ? keys[i] == static_cast<uint32_t>(singleton)
          : std::find(members.begin(), members.end(), keys[i]) != members.end();
        if (member && (present & (uint64_t(1) << i))) expected |= uint64_t(1) << i;
      }
      if (bulk::region_reference_mask(values, width, present, domain, singleton) != expected)
        return -1;
      ++checked;
    }
  }
  return checked;
}
}

extern "C" int dtlv_check_reference_scan(uint32_t seed) {
  int on_worker = 0;
  std::thread worker([&] { on_worker = check(seed ^ 0xa5a5a5a5u); });
  const int on_caller = check(seed);
  worker.join();
  return on_caller < 0 || on_worker < 0 ? -1 : on_caller + on_worker;
}
