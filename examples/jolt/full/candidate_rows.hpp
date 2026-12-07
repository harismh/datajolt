#pragma once
#include <algorithm>
#include <array>
#include <cerrno>
#include <charconv>
#include <cstdint>
#include <cstring>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <stdexcept>
#include <string>
#include <system_error>
#include <unistd.h>
#include <vector>

namespace bulk {
inline constexpr size_t default_candidate_bytes = 32u << 20;

inline size_t candidate_budget() {
  const char *text = std::getenv("DATALEVIN_JOLT_CANDIDATE_BYTES");
  if (!text)
    return default_candidate_bytes;
  std::string input(text);
  size_t size = 0;
  auto end = input.data() + input.size();
  auto parsed = std::from_chars(input.data(), end, size);
  if (parsed.ec != std::errc{} || parsed.ptr != end || !size)
    throw std::runtime_error("Invalid DATALEVIN_JOLT_CANDIDATE_BYTES");
  return size;
}

// Row offsets stay in memory up to the per-group payload budget. Broad
// intermediates switch to an unlinked, private scratch file. Compaction
// overwrites completed blocks in place and never writes ahead of the reader.
class CandidateRows {
  static constexpr size_t max_spill_batch_bytes = 64u << 10;
  struct Close {
    void operator()(FILE *file) const { std::fclose(file); }
  };
  using File = std::unique_ptr<FILE, Close>;
  uint64_t base = 0;
  size_t budget = default_candidate_bytes;
  mutable size_t disk_count = 0;
  bool wide = false;
  mutable bool appending = false;
  std::vector<uint32_t> offsets;
  std::vector<uint64_t> wide_rows;
  mutable std::vector<unsigned char> pending;
  size_t spill_batch_bytes = 0;
#ifdef DATALEVIN_JOLT_SPILL_TESTS
  mutable size_t spill_write_calls = 0;
#endif
  File file;

  [[noreturn]] static void error(const char *action) {
    throw std::system_error(errno ? errno : EIO, std::generic_category(),
                            action);
  }
  static File scratch() {
    const char *dir = std::getenv("DATALEVIN_JOLT_SPILL_DIR");
    if (!dir)
      dir = std::getenv("TMPDIR");
    if (!dir)
      dir = "/tmp";
    std::string path = std::string(dir) + "/dtlv-candidates-XXXXXX";
    int fd = ::mkstemp(path.data());
    if (fd < 0)
      error("Create candidate spill");
    if (::unlink(path.c_str()) != 0) {
      auto saved = errno;
      ::close(fd);
      errno = saved;
      error("Unlink candidate spill");
    }
    auto stream = ::fdopen(fd, "w+b");
    if (!stream) {
      auto saved = errno;
      ::close(fd);
      errno = saved;
      error("Open candidate spill");
    }
    return File(stream);
  }
  template <class T> void seek(size_t position) const {
    if (position > uint64_t(INT64_MAX) / sizeof(T))
      throw std::length_error("Candidate spill too large");
    if (::fseeko(file.get(), static_cast<off_t>(position * sizeof(T)),
                 SEEK_SET) != 0)
      error("Seek candidate spill");
    appending = false;
  }
  template <class T> void write(const T *data, size_t n) const {
    if (n) {
#ifdef DATALEVIN_JOLT_SPILL_TESTS
      ++spill_write_calls;
#endif
      if (std::fwrite(data, sizeof(T), n, file.get()) != n)
        error("Write candidate spill");
    }
  }
  void write_bytes(const unsigned char *data, size_t n) const {
    if (n) {
#ifdef DATALEVIN_JOLT_SPILL_TESTS
      ++spill_write_calls;
#endif
      if (std::fwrite(data, 1, n, file.get()) != n)
        error("Write candidate spill");
    }
  }
  template <class T> void flush_pending() const {
    if (pending.empty())
      return;
    require_pending_alignment<T>();
    const auto count = pending.size() / sizeof(T);
    if (!appending)
      seek<T>(disk_count);
    write_bytes(pending.data(), pending.size());
    disk_count += count;
    pending.clear();
    appending = true;
  }
  template <class T> void require_pending_alignment() const {
    if (pending.size() % sizeof(T))
      throw std::logic_error("Invalid candidate spill buffer");
  }
  template <class T> size_t batch_elements() const {
    return spill_batch_bytes / sizeof(T);
  }
  template <class T> void read(size_t position, T *data, size_t n) const {
    require_pending_alignment<T>();
    const auto end = position + n;
    const auto disk_end = std::min(end, disk_count);
    if (position < disk_end) {
      const auto disk_n = disk_end - position;
      seek<T>(position);
      if (std::fread(data, sizeof(T), disk_n, file.get()) != disk_n)
        error("Read candidate spill");
    }
    if (end > disk_count) {
      const auto buffered_from = position < disk_count ? 0 : position - disk_count;
      const auto buffered_n = end - std::max(position, disk_count);
      std::memcpy(data + (position < disk_count ? disk_count - position : 0),
                  pending.data() + buffered_from * sizeof(T),
                  buffered_n * sizeof(T));
    }
  }
  template <class T> void append(std::vector<T> &rows, T row) {
    const auto limit = budget / sizeof(T);
    if (!file && rows.size() < limit) {
      if (rows.size() == rows.capacity()) {
        const auto cap = rows.capacity();
        rows.reserve(cap ? cap + std::min(cap, limit - cap) : 1);
      }
      rows.push_back(row);
      return;
    }
    if (!file) {
      auto candidate = scratch();
#ifdef DATALEVIN_JOLT_SPILL_TESTS
      if (!rows.empty())
        ++spill_write_calls;
#endif
      if (!rows.empty() &&
          std::fwrite(rows.data(), sizeof(T), rows.size(), candidate.get()) != rows.size())
        error("Write candidate spill");
      file = std::move(candidate);
      disk_count = rows.size();
      std::vector<T>().swap(rows);
      if (budget >= 2 * sizeof(T)) {
        const auto batch = std::min(max_spill_batch_bytes, budget) / sizeof(T);
        try {
          pending.reserve(batch * sizeof(T));
          spill_batch_bytes = batch * sizeof(T);
        } catch (const std::bad_alloc &) {
          spill_batch_bytes = 0;
        }
      }
      appending = true;
    }
    if (!appending)
      seek<T>(disk_count);
    const auto batch = batch_elements<T>();
    if (!batch) {
      write(&row, 1);
      ++disk_count;
    } else {
      if (pending.size() == batch * sizeof(T))
        flush_pending<T>();
      const auto *bytes = reinterpret_cast<const unsigned char *>(&row);
      pending.insert(pending.end(), bytes, bytes + sizeof(T));
    }
    appending = true;
  }
  template <class T, class F> bool any_disk(F match) const {
    std::array<T, 4096> block;
    const auto count = size();
    for (size_t from = 0; from < count;) {
      size_t n = std::min(block.size(), count - from);
      read(from, block.data(), n);
      for (size_t i = 0; i < n; ++i)
        if (match(base + block[i]))
          return true;
      from += n;
    }
    return false;
  }
  template <class T, class F> void compact_disk(std::vector<T> &rows, F keep) {
    flush_pending<T>();
    std::array<T, 4096> block;
    size_t to = 0;
    for (size_t from = 0; from < disk_count;) {
      auto n = std::min(block.size(), disk_count - from);
      read(from, block.data(), n);
      auto end = std::remove_if(block.begin(), block.begin() + n,
                                [&](T off) { return !keep(base + off); });
      auto kept = static_cast<size_t>(end - block.begin());
      if (kept && (to != from || kept != n)) {
        seek<T>(to);
        write(block.data(), kept);
      }
      from += n;
      to += kept;
    }
    if (to < disk_count) {
      seek<T>(to); // flush writes before changing the underlying file length
      if (::ftruncate(::fileno(file.get()),
                      static_cast<off_t>(to * sizeof(T))) != 0)
        error("Truncate candidate spill");
      disk_count = to;
      if (disk_count <= budget / sizeof(T) / 2) {
        std::vector<unsigned char>().swap(pending);
        rows.resize(disk_count);
        if (disk_count)
          read(0, rows.data(), disk_count);
        file.reset();
        disk_count = 0;
        appending = false;
      }
    }
  }

public:
  void set_extent(uint64_t lo, uint64_t hi,
                  size_t bytes = default_candidate_bytes) {
    base = lo;
    wide = hi > lo && hi - lo > UINT32_MAX;
    budget = bytes;
  }
  void set_budget(size_t bytes) { budget = bytes; }
  bool spilled() const { return bool(file); }
#ifdef DATALEVIN_JOLT_SPILL_TESTS
  size_t spill_write_calls_for_testing() const { return spill_write_calls; }
#endif
  size_t size() const {
    return file ? disk_count + pending.size() / (wide ? sizeof(uint64_t) : sizeof(uint32_t))
                : wide ? wide_rows.size() : offsets.size();
  }
  bool empty() const { return size() == 0; }
  uint64_t at(size_t i) const {
    if (!file)
      return base + (wide ? wide_rows[i] : offsets[i]);
    if (wide) {
      uint64_t off;
      read(i, &off, 1);
      return base + off;
    }
    uint32_t off;
    read(i, &off, 1);
    return base + off;
  }
  void add(uint64_t id) {
    if (wide)
      append(wide_rows, id - base);
    else
      append(offsets, static_cast<uint32_t>(id - base));
  }
  template <class F> bool any(F match) const {
    if (file)
      return wide ? any_disk<uint64_t>(match) : any_disk<uint32_t>(match);
    if (wide) {
      for (auto off : wide_rows)
        if (match(base + off))
          return true;
    } else {
      for (auto off : offsets)
        if (match(base + off))
          return true;
    }
    return false;
  }
  template <class F> void each(F emit) const {
    any([&](auto id) {
      emit(id);
      return false;
    });
  }
  template <class F> void retain(F keep) {
    if (file) {
      if (wide)
        compact_disk(wide_rows, keep);
      else
        compact_disk(offsets, keep);
    } else if (wide)
      wide_rows.erase(
          std::remove_if(wide_rows.begin(), wide_rows.end(),
                         [&](auto off) { return !keep(base + off); }),
          wide_rows.end());
    else
      offsets.erase(std::remove_if(offsets.begin(), offsets.end(),
                                   [&](auto off) { return !keep(base + off); }),
                    offsets.end());
  }
};
} // namespace bulk
