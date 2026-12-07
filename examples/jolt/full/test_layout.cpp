#include "columns.hpp"
#include <algorithm>
#include <array>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <limits>
#include <stdexcept>
#include <string>
#include <unistd.h>

using namespace bulk;

static void check(bool ok, const char *message) {
  if (!ok)
    throw std::runtime_error(message);
}

static void write_bytes(const fs::path &path, const void *data, size_t size) {
  std::ofstream out(path, std::ios::binary);
  out.write(static_cast<const char *>(data), static_cast<std::streamsize>(size));
}

int main() {
  check(value_width('s', UINT32_MAX) == 4, "u32 string-offset boundary narrowed incorrectly");
  check(value_width('s', uint64_t(UINT32_MAX) + 1) == 8, "wide string offset truncated");
  check(value_width('r', UINT32_MAX) == 4, "u32 ref boundary narrowed incorrectly");
  check(value_width('r', uint64_t(UINT32_MAX) + 1) == 8, "wide ref truncated");
  check(value_width('s', 0, true) == 8 && value_width('r', 0, true) == 8,
        "forced-wide fixture did not select u64");
  check(value_width('l', 0, false) == 8, "signed long must stay 64-bit");
  bool overflow = false;
  try { (void)checked_add(UINT64_MAX, 1, "test offset"); }
  catch (const std::runtime_error &) { overflow = true; }
  check(overflow, "offset addition overflow was not rejected");

  char temp[] = "/tmp/dtlv-layout-XXXXXX";
  char *created = ::mkdtemp(temp);
  check(created != nullptr, "mkdtemp failed");
  fs::path dir(created);
  try {
    const std::array<uint32_t, 2> narrow{UINT32_MAX, 17};
    const std::array<unsigned char, 1> narrow_bits{0x01};
    write_bytes(dir / "0.v", narrow.data(), sizeof(narrow));
    write_bytes(dir / "0.b", narrow_bits.data(), narrow_bits.size());
    Column narrow_col(dir, 0, ":fact/ref", 'r', uint8_t(4), 10, 11, 1);
    check(narrow_col.has(10) && !narrow_col.has(11), "narrow presence bitmap mismatch");
    check(narrow_col.raw(10) == UINT32_MAX, "u32 max was not zero-extended");

    const uint64_t wide_ref = (uint64_t(1) << 32) + 9;
    const std::array<unsigned char, 8> wide_value{
        static_cast<unsigned char>(wide_ref), static_cast<unsigned char>(wide_ref >> 8),
        static_cast<unsigned char>(wide_ref >> 16), static_cast<unsigned char>(wide_ref >> 24),
        static_cast<unsigned char>(wide_ref >> 32), static_cast<unsigned char>(wide_ref >> 40),
        static_cast<unsigned char>(wide_ref >> 48), static_cast<unsigned char>(wide_ref >> 56)};
    const std::array<unsigned char, 1> present{0x04};
    std::array<unsigned char, 24> wide_bytes{};
    std::copy(wide_value.begin(), wide_value.end(), wide_bytes.begin() + 16);
    write_bytes(dir / "1.v", wide_bytes.data(), wide_bytes.size());
    write_bytes(dir / "1.b", present.data(), present.size());
    Column wide_col(dir, 1, ":fact/wide", 'r', uint8_t(8), 20, 22, 1);
    check(!wide_col.has(20) && !wide_col.has(21) && wide_col.has(22), "wide bitmap mismatch");
    check(wide_col.raw(22) == wide_ref, "wide reference lost high bits");

    const uint64_t signed_min_bits = uint64_t(1) << 63;
    write_bytes(dir / "2.v", &signed_min_bits, sizeof(signed_min_bits));
    write_bytes(dir / "2.b", present.data(), 1);
    Column legacy_v1(dir, 2, ":fact/long", 'l', 30, 30, 1);
    check(legacy_v1.value_bytes == 8 && legacy_v1.raw(30) == signed_min_bits,
          "legacy seven-argument V1 constructor changed signed bits");

    bool invalid_width = false;
    try { Column bad(dir, 0, ":fact/bad", 'r', uint8_t(3), 10, 11, 1); }
    catch (const std::runtime_error &) { invalid_width = true; }
    check(invalid_width, "invalid width metadata was accepted");
    fs::remove_all(dir);
  } catch (...) {
    fs::remove_all(dir);
    throw;
  }
  std::cout << "LAYOUT-CPP-PASSED\n";
}
