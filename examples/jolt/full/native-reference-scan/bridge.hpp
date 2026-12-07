#pragma once
#include "../join_domain.hpp"
#include "../packed_scan.hpp"
#include <stdexcept>

namespace bulk {
struct ReferenceBlock {
  const char *values;
  unsigned rows;
  const Bits &domain;
};

extern "C" int64_t dtlv_region_run(int64_t block, int64_t present,
                                   int64_t singleton, int64_t *matches);
#ifdef DTLV_REGION_COVERAGE
void record_region_block(unsigned rows, uint64_t present, uint64_t matches, bool singleton);
#endif

inline uint64_t region_reference_mask(const char *values, unsigned rows, uint64_t present,
                                      const Bits &domain, int64_t singleton) {
  const ReferenceBlock block{values, rows, domain};
  int64_t matches;
  if (dtlv_region_run(reinterpret_cast<intptr_t>(&block), static_cast<int64_t>(present),
                      singleton, &matches) != 0)
    throw std::runtime_error("Jolt native reference scan failed");
#ifdef DTLV_REGION_COVERAGE
  record_region_block(rows, present, static_cast<uint64_t>(matches), singleton >= 0);
#endif
  return static_cast<uint64_t>(matches);
}
} // namespace bulk
