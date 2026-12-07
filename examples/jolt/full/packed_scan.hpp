#pragma once
#include <algorithm>
#include <cstdint>
#include <cstring>
#if defined(__aarch64__) && defined(__ARM_NEON)
#include <arm_neon.h>
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

namespace bulk {
inline uint64_t packed_low_bits(unsigned n) {
  return n == 64 ? UINT64_MAX : (uint64_t(1) << n) - 1;
}

// The bitmap is little-endian in row order. The final byte can be partial,
// and a full word starting at a non-byte boundary may need a ninth byte.
inline uint64_t packed_presence(const char *bitmap, uint64_t row, unsigned n) {
  const unsigned shift = row & 7;
  const unsigned bytes = (shift + n + 7) / 8;
  const char *start = bitmap + row / 8;
  const unsigned head = std::min(bytes, 8u);
  uint64_t word = 0;
#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
  if (n == 64)
    std::memcpy(&word, start, sizeof(word));
  else
    std::memcpy(&word, start, head);
#else
  for (unsigned i = 0; i < head; ++i)
    word |= uint64_t(static_cast<unsigned char>(start[i])) << (i * 8);
#endif
  word >>= shift;
  if (bytes == 9)
    word |= uint64_t(static_cast<unsigned char>(start[8])) << (64 - shift);
  return word & packed_low_bits(n);
}

inline uint32_t packed_reference(const char *values, uint64_t row) {
  uint32_t value;
  std::memcpy(&value, values + row * sizeof(value), sizeof(value));
  return value;
}

inline uint64_t packed_equal(const char *values, unsigned n, uint32_t key) {
  uint64_t word = 0;
  unsigned i = 0;
#if defined(__aarch64__) && defined(__ARM_NEON)
  const auto target = vdupq_n_u32(key);
  const uint8x8_t lane_bits = {1, 2, 4, 8, 16, 32, 64, 128};
  for (; i + 8 <= n; i += 8) {
    uint32x4_t left, right;
    std::memcpy(&left, values + i * sizeof(key), sizeof(left));
    std::memcpy(&right, values + (i + 4) * sizeof(key), sizeof(right));
    const auto equal = vcombine_u16(vmovn_u32(vceqq_u32(left, target)),
                                    vmovn_u32(vceqq_u32(right, target)));
    word |= uint64_t(vaddv_u8(vand_u8(vmovn_u16(equal), lane_bits))) << i;
  }
#elif defined(__SSE2__)
  int32_t pattern;
  std::memcpy(&pattern, &key, sizeof(pattern));
  const auto target = _mm_set1_epi32(pattern);
  for (; i + 4 <= n; i += 4) {
    __m128i lanes;
    std::memcpy(&lanes, values + i * sizeof(key), sizeof(lanes));
    word |= uint64_t(_mm_movemask_ps(_mm_castsi128_ps(_mm_cmpeq_epi32(lanes, target)))) << i;
  }
#endif
  for (; i < n; ++i)
    word |= uint64_t(packed_reference(values, i) == key) << i;
  return word;
}
} // namespace bulk
