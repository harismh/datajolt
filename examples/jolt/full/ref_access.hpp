#pragma once
#include "columns.hpp"
#include <algorithm>
#include <array>
#include <memory>
#include <mutex>

namespace bulk {
// Value ranges over immutable reference columns let a selective semijoin bypass
// whole row blocks. The summary is data-only and shared by queries on one
// Store.
struct Zone {
  uint64_t low = UINT64_MAX, high = 0;
};
inline constexpr uint64_t zone_size = 1024;
// A tile keeps 16-bit row offsets grouped by the low bits of a reference.
// The original column and domain are checked on each hit, so hash collisions
// only add work. No query-specific values or result rows enter the directory.
struct RefDirectory {
  static constexpr uint32_t tile_rows = 1u << 16, buckets = 1u << 12;
  std::vector<uint32_t> offsets;
  std::vector<uint16_t> rows;
  static size_t bytes(uint64_t width) {
    auto tiles = (width + tile_rows - 1) / tile_rows;
    return width * sizeof(uint16_t) + tiles * (buckets + 1) * sizeof(uint32_t);
  }
  explicit RefDirectory(const Column &c) {
    auto width = c.hi - c.lo + 1;
    auto tiles = (width + tile_rows - 1) / tile_rows;
    offsets.resize(tiles * (buckets + 1));
    rows.reserve(width);
    for (size_t t = 0; t < tiles; t++) {
      auto start = t * tile_rows;
      auto n = std::min<uint64_t>(tile_rows, width - start);
      auto *counts = offsets.data() + t * (buckets + 1);
      auto bucket = [&](size_t i) { return c.raw(c.lo + start + i) % buckets; };
      for (size_t i = 0; i < n; i++)
        counts[1 + bucket(i)]++;
      counts[0] = static_cast<uint32_t>(rows.size());
      for (size_t i = 0; i < buckets; i++)
        counts[i + 1] += counts[i];
      rows.resize(counts[buckets]);
      std::array<uint32_t, buckets> cursor;
      std::copy_n(counts, buckets, cursor.begin());
      for (size_t i = 0; i < n; i++)
        rows[cursor[bucket(i)]++] = static_cast<uint16_t>(i);
    }
  }
  template <class F>
  void visit(const Column &c, uint64_t lo, uint64_t hi,
             const std::vector<uint32_t> &keys, F emit) const {
    std::vector<uint32_t> selected;
    for (auto k : keys)
      selected.push_back(k % buckets);
    std::sort(selected.begin(), selected.end());
    selected.erase(std::unique(selected.begin(), selected.end()),
                   selected.end());
    size_t first = (lo - c.lo) / tile_rows, last = (hi - c.lo) / tile_rows;
    for (size_t t = first; t <= last; t++) {
      auto origin = c.lo + t * tile_rows;
      auto counts = offsets.data() + t * (buckets + 1);
      for (auto b : selected)
        for (size_t i = counts[b]; i < counts[b + 1]; i++) {
          auto id = origin + rows[i];
          if (id >= lo && id <= hi)
            emit(id);
        }
    }
  }
};
class RefAccess {
  size_t directory_bytes = 0;
  std::map<const Column *, std::unique_ptr<RefDirectory>> directories;
  const RefDirectory *directory(const Column &c,
                                const std::vector<uint32_t> &keys) {
    std::lock_guard<std::mutex> guard(lock);
    auto it = directories.find(&c);
    if (it != directories.end())
      return it->second.get();
    uint64_t width = c.hi - c.lo + 1;
    constexpr size_t limit = 256u << 20;
    if (width > UINT32_MAX ||
        RefDirectory::bytes(width) > limit - directory_bytes)
      return nullptr;
    // A skewed, low-cardinality column is cheaper to scan than to index.
    std::array<bool, RefDirectory::buckets> chosen{};
    for (auto k : keys)
      chosen[k % RefDirectory::buckets] = true;
    size_t frequent = 0;
    const auto step = std::max<uint64_t>(1, width / 512);
    for (uint64_t i = 0; i < width; i += step)
      if (chosen[c.raw(c.lo + i) % RefDirectory::buckets])
        frequent++;
    if (frequent > 64)
      return nullptr;
    // This is an optional read accelerator. A failed allocation still leaves
    // the immutable column available for a range scan.
    std::unique_ptr<RefDirectory> built;
    try {
      built = std::make_unique<RefDirectory>(c);
    } catch (const std::bad_alloc &) {
      return nullptr;
    }
    auto inserted = directories.emplace(&c, std::move(built));
    directory_bytes += RefDirectory::bytes(width);
    return inserted.first->second.get();
  }
  std::mutex lock;
  std::map<const Column *, std::vector<Zone>> summaries;
  const std::vector<Zone> &zones(const Column &c) {
    std::lock_guard<std::mutex> guard(lock);
    auto found = summaries.find(&c);
    if (found != summaries.end())
      return found->second;
    const auto width = c.hi - c.lo + 1;
    std::vector<Zone> blocks((width + zone_size - 1) / zone_size);
    for (size_t n = 0; n < blocks.size(); n++) {
      auto &z = blocks[n];
      const uint64_t limit = std::min(width, (n + 1) * zone_size);
      for (uint64_t offset = n * zone_size; offset < limit; offset++) {
        const auto ref = c.raw(c.lo + offset);
        if (ref) {
          z.low = std::min(z.low, ref);
          z.high = std::max(z.high, ref);
        }
      }
    }
    return summaries.emplace(&c, std::move(blocks)).first->second;
  }

public:
  // The caller checks the exact reference, datom presence and every remaining
  // predicate. This traversal may emit extra candidates on bucket collisions.
  template <class F>
  void visit(const Column &ref, uint64_t lo, uint64_t hi,
             std::vector<uint32_t> keys, F emit) {

    std::sort(keys.begin(), keys.end());
    const auto &blocks = zones(ref);
    std::vector<std::pair<uint64_t, uint64_t>> ranges;
    uint64_t examined = 0;
    for (uint64_t start = lo; start <= hi;) {
      auto block = (start - ref.lo) / zone_size;
      auto end = std::min(hi + 1, ref.lo + (block + 1) * zone_size);
      const auto &z = blocks[block];
      auto key = std::lower_bound(keys.begin(), keys.end(), z.low);
      if (key != keys.end() && *key <= z.high) {
        examined += end - start;
        if (!ranges.empty() && ranges.back().second == start)
          ranges.back().second = end;
        else
          ranges.emplace_back(start, end);
      }
      start = end;
    }
    const RefDirectory *index = nullptr;
    if (keys.size() <= 32 && examined > (hi - lo + 1) / 8)
      index = directory(ref, keys);
    if (index) {
      index->visit(ref, lo, hi, keys, emit);
    } else {
      for (auto [start, end] : ranges)
        for (auto id = start; id < end; id++)
          emit(id);
    }
  }
};
} // namespace bulk
