#include "reference_region.hpp"

extern "C" int64_t dtlv_region_reference_at(int64_t handle, int64_t lane) {
  const auto &block = *reinterpret_cast<const bulk::ReferenceBlock *>(handle);
  if (lane < 0 || static_cast<uint64_t>(lane) >= block.rows)
    return -1;
  return bulk::packed_reference(block.values, static_cast<uint64_t>(lane));
}

extern "C" int64_t dtlv_region_domain_word(int64_t handle, int64_t key) {
  const auto &block = *reinterpret_cast<const bulk::ReferenceBlock *>(handle);
  if (key < 0 || static_cast<uint64_t>(key) > UINT32_MAX)
    return 0;
  return static_cast<int64_t>(block.domain.narrow_bitmap_word(static_cast<uint32_t>(key)));
}

extern "C" int64_t dtlv_region_lowest_lane(int64_t mask) {
  return mask ? __builtin_ctzll(static_cast<uint64_t>(mask)) : 64;
}

#ifdef DTLV_REGION_COVERAGE
#include <atomic>
namespace bulk {
namespace {
std::atomic<uint64_t> calls{}, lanes{}, occupied{}, matched{}, single_calls{};
}
void record_region_block(unsigned rows, uint64_t present, uint64_t matches, bool singleton) {
  calls.fetch_add(1, std::memory_order_relaxed);
  lanes.fetch_add(rows, std::memory_order_relaxed);
  occupied.fetch_add(__builtin_popcountll(present), std::memory_order_relaxed);
  matched.fetch_add(__builtin_popcountll(matches), std::memory_order_relaxed);
  if (singleton)
    single_calls.fetch_add(1, std::memory_order_relaxed);
}
extern "C" uint64_t dtlv_region_calls() { return calls.load(); }
extern "C" uint64_t dtlv_region_lanes() { return lanes.load(); }
extern "C" uint64_t dtlv_region_occupied() { return occupied.load(); }
extern "C" uint64_t dtlv_region_matched() { return matched.load(); }
extern "C" uint64_t dtlv_region_single_calls() { return single_calls.load(); }
} // namespace bulk
#endif
