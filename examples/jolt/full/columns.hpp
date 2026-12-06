#pragma once
#include <cstdint>
#include <fcntl.h>
#include <filesystem>
#include <fstream>
#include <map>
#include <stdexcept>
#include <string>
#include <string_view>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

namespace bulk {
namespace fs = std::filesystem;
inline void require(bool ok, const std::string &msg) {
  if (!ok)
    throw std::runtime_error(msg);
}

struct Mapping {
  int fd = -1;
  const char *data = nullptr;
  size_t size = 0;
  explicit Mapping(const fs::path &file) {
    fd = ::open(file.c_str(), O_RDONLY);
    require(fd >= 0, "Cannot open " + file.string());
    struct stat s{};
    if (fstat(fd, &s) || s.st_size < 0) {
      ::close(fd);
      throw std::runtime_error("Cannot stat " + file.string());
    }
    size = size_t(s.st_size);
    if (size) {
      void *p = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
      if (p == MAP_FAILED) {
        ::close(fd);
        throw std::runtime_error("Cannot map " + file.string());
      }
      data = static_cast<const char *>(p);
    }
  }
  Mapping(const Mapping &) = delete;
  Mapping &operator=(const Mapping &) = delete;
  ~Mapping() {
    if (data)
      munmap(const_cast<char *>(data), size);
    if (fd >= 0)
      ::close(fd);
  }
};

// Strings point into strings.bin; missingness is in the occupancy bitmap so
// all signed 64-bit integers remain representable, including -1.
struct Column {
  std::string name;
  char type;
  uint64_t lo, hi, count;
  Mapping values, present;
  Column(const fs::path &dir, int a, std::string n, char t, uint64_t l,
         uint64_t h, uint64_t c)
      : name(std::move(n)), type(t), lo(l), hi(h), count(c),
        values(dir / (std::to_string(a) + ".v")),
        present(dir / (std::to_string(a) + ".b")) {
    auto width = count ? hi - lo + 1 : 0;
    require(hi >= lo && width <= SIZE_MAX / 8 && values.size == 8 * width &&
                present.size == (width + 7) / 8,
            "Invalid bulk column " + name);
  }
  bool has(uint64_t e) const {
    if (!count || e < lo || e > hi)
      return false;
    auto i = e - lo;
    return (static_cast<unsigned char>(present.data[i >> 3]) &
            (1u << (i & 7))) != 0;
  }
  uint64_t raw(uint64_t e) const {
    return reinterpret_cast<const uint64_t *>(values.data)[e - lo];
  }
};
inline uint32_t be32(const char *p) {
  auto b = reinterpret_cast<const unsigned char *>(p);
  return (uint32_t(b[0]) << 24) | (uint32_t(b[1]) << 16) |
         (uint32_t(b[2]) << 8) | b[3];
}
inline uint64_t be64(const char *p) {
  return (uint64_t(be32(p)) << 32) | be32(p + 4);
}
} // namespace bulk
