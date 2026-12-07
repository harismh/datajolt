#pragma once
#include <algorithm>
#include <cstdint>
#include <cstddef>
#include <cstring>
#include <fcntl.h>
#include <filesystem>
#include <fstream>
#include <functional>
#include <map>
#include <stdexcept>
#include <string>
#include <string_view>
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

inline fs::path reference_index_directory(fs::path store, bool single_file = false) {
  return single_file ? store.concat(".jolt-ref-index") : store / "jolt-ref-index";
}

struct BlobSource {
  fs::path directory;
  fs::path reference_directory;
  std::string snapshot_identity;
  std::function<std::string_view(std::string_view)> borrow;

  explicit BlobSource(fs::path dir)
      : directory(std::move(dir)), reference_directory(reference_index_directory(directory)) {}
  explicit BlobSource(std::function<std::string_view(std::string_view)> borrow,
                      std::string snapshot_identity = {}, fs::path index_dir = {})
      : reference_directory(std::move(index_dir)),
        snapshot_identity(std::move(snapshot_identity)), borrow(std::move(borrow)) {}
};

struct FileIdentity {
  uint64_t device = 0, inode = 0, size = 0;
  int64_t mtime_sec = 0, mtime_nsec = 0, ctime_sec = 0, ctime_nsec = 0;
  uint8_t valid = 0;
  uint8_t reserved[7]{};
};
static_assert(sizeof(FileIdentity) == 64, "FileIdentity serialized size changed");
static_assert(offsetof(FileIdentity, valid) == 56, "FileIdentity layout changed");

struct Mapping {
  int fd = -1;
  const char *data = nullptr;
  size_t size = 0;
  FileIdentity identity;
  Mapping() = default;
  explicit Mapping(const fs::path &file) { open(file); }
  Mapping(const BlobSource &source, const std::string &name) {
    if (source.borrow) {
      const auto bytes = source.borrow(name);
      data = bytes.data();
      size = bytes.size();
    } else {
      open(source.directory / name);
    }
  }

private:
  void open(const fs::path &file) {
    fd = ::open(file.c_str(), O_RDONLY);
    require(fd >= 0, "Cannot open " + file.string());
    struct stat s{};
    if (fstat(fd, &s) || s.st_size < 0) {
      ::close(fd);
      throw std::runtime_error("Cannot stat " + file.string());
    }
    size = size_t(s.st_size);
    identity.device = static_cast<uint64_t>(s.st_dev);
    identity.inode = static_cast<uint64_t>(s.st_ino);
    identity.size = static_cast<uint64_t>(s.st_size);
#if defined(__APPLE__)
    identity.mtime_sec = s.st_mtimespec.tv_sec;
    identity.mtime_nsec = s.st_mtimespec.tv_nsec;
    identity.ctime_sec = s.st_ctimespec.tv_sec;
    identity.ctime_nsec = s.st_ctimespec.tv_nsec;
#else
    identity.mtime_sec = s.st_mtim.tv_sec;
    identity.mtime_nsec = s.st_mtim.tv_nsec;
    identity.ctime_sec = s.st_ctim.tv_sec;
    identity.ctime_nsec = s.st_ctim.tv_nsec;
#endif
    identity.valid = true;
    if (size) {
      void *p = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
      if (p == MAP_FAILED) {
        ::close(fd);
        throw std::runtime_error("Cannot map " + file.string());
      }
      data = static_cast<const char *>(p);
    }
  }
public:
  Mapping(const Mapping &) = delete;
  Mapping &operator=(const Mapping &) = delete;
  ~Mapping() {
    if (fd >= 0 && data)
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
  uint8_t value_bytes;
  uint64_t lo, hi, count;
  Mapping values, present;
  std::vector<std::pair<uint64_t, uint64_t>> sparse_values;
  const Mapping *strings = nullptr;
  fs::path reference_directory;
  std::string snapshot_identity;
  Column(std::string n, char t, std::vector<std::pair<uint64_t, uint64_t>> rows)
      : name(std::move(n)), type(t), value_bytes(8), lo(rows.empty() ? 0 : rows.front().first),
        hi(rows.empty() ? 0 : rows.back().first), count(rows.size()), sparse_values(std::move(rows)) {}
  Column(const fs::path &dir, int a, std::string n, char t, uint64_t l,
         uint64_t h, uint64_t c)
      : Column(dir, a, std::move(n), t, 8, l, h, c) {}
  Column(const fs::path &dir, int a, std::string n, char t, uint8_t bytes,
         uint64_t l, uint64_t h, uint64_t c)
      : Column(BlobSource(dir), a, std::move(n), t, bytes, l, h, c) {}
  Column(const BlobSource &source, int a, std::string n, char t, uint8_t bytes,
         uint64_t l, uint64_t h, uint64_t c)
      : name(std::move(n)), type(t), value_bytes(bytes), lo(l), hi(h), count(c),
        values(source, std::to_string(a) + ".v"),
        present(source, std::to_string(a) + ".b"),
        reference_directory(source.reference_directory), snapshot_identity(source.snapshot_identity) {
    require(valid_value_width(type, value_bytes), "Invalid value width in " + name);
    require(hi >= lo && (!count || hi - lo < UINT64_MAX),
            "Invalid entity domain in " + name);
    const uint64_t domain = count ? hi - lo + 1 : 0;
    const uint64_t bitmap_size = domain / 8 + (domain % 8 != 0);
    require(domain <= SIZE_MAX / value_bytes && bitmap_size <= SIZE_MAX &&
                values.size == size_t(domain) * value_bytes &&
                present.size == size_t(bitmap_size),
            "Invalid bulk column " + name);
  }
  bool has(uint64_t e) const {
    if (!count || e < lo || e > hi)
      return false;
    if (!sparse_values.empty()) {
      auto it = sparse_position(e);
      return it != sparse_values.end() && it->first == e;
    }
    auto i = e - lo;
    return (static_cast<unsigned char>(present.data[i >> 3]) &
            (1u << (i & 7))) != 0;
  }
  uint64_t raw(uint64_t e) const {
    if (!sparse_values.empty()) {
      auto it = sparse_position(e);
      require(it != sparse_values.end() && it->first == e, "Missing sparse field");
      return it->second;
    }
    const char *p = values.data + size_t(e - lo) * value_bytes;
    if (value_bytes == 4) {
      uint32_t value;
      std::memcpy(&value, p, sizeof(value));
      return value;
    }
    uint64_t value;
    std::memcpy(&value, p, sizeof(value));
    return value;
  }
private:
  std::vector<std::pair<uint64_t, uint64_t>>::const_iterator sparse_position(uint64_t e) const {
    return std::lower_bound(sparse_values.begin(), sparse_values.end(), e,
                            [](const auto &row, uint64_t id) { return row.first < id; });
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
