#pragma once
#include <cstdint>
#include <limits>
#include <stdexcept>
#include <string>

namespace bulk {
inline constexpr char v1_magic[] = "DTLV-JOLT-BULK-LE64-V1";
inline constexpr char v2_magic[] = "DTLV-JOLT-BULK-MIXED-LE-V2";

inline uint8_t value_width(char type, uint64_t maximum, bool force_wide = false) {
  if (type == 'l' || type == 'd')
    return 8; // preserve signed integers and IEEE-754 doubles
  if (type != 's' && type != 'r' && type != 't')
    throw std::runtime_error("Invalid value type for width selection");
  if (force_wide || maximum > std::numeric_limits<uint32_t>::max())
    return 8;
  return 4;
}

inline bool valid_value_width(char type, uint8_t width) {
  if (type == 'l' || type == 'd')
    return width == 8;
  return (type == 's' || type == 'r' || type == 't') && (width == 4 || width == 8);
}

inline uint64_t checked_add(uint64_t a, uint64_t b, const std::string &what) {
  if (b > std::numeric_limits<uint64_t>::max() - a)
    throw std::runtime_error("Overflow in " + what);
  return a + b;
}
} // namespace bulk
