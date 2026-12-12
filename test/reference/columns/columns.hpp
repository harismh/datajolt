#pragma once
#include <algorithm>
#include <cstdint>
#include <cstddef>
#include <cstring>
#include <fcntl.h>
#include <filesystem>
#include <fstream>
#include <map>
#include <stdexcept>
#include <string>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>
#include "layout.hpp"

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
    if (fd >= 0 && data)
      munmap(const_cast<char *>(data), size);
    if (fd >= 0)
      ::close(fd);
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
