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
struct ExactRefLimits {
  static constexpr uint64_t min_keys = 33, max_keys = 4096;
  static constexpr uint64_t max_column_rows = 40u << 20;
  static constexpr uint64_t max_key_span = 4u << 20;
  static constexpr uint64_t max_postings = 256u << 10;
  uint64_t min_column_rows = 1u << 20;
  uint64_t build_rows = 8 * max_column_rows;
  size_t bytes = 32u << 20;
};

struct ExactRefStats {
  uint64_t builds = 0, build_rows = 0, sample_rows = 0;
  uint64_t speculative_build_rows = 0;
  uint64_t cold_visits = 0, retained_visits = 0, emitted = 0, fallbacks = 0;
  size_t bytes = 0;
};

class RefAccess {
  using Postings = std::vector<uint32_t>;
  using ExactColumn = std::map<uint32_t, Postings>;
  static constexpr size_t private_limit = 256u << 20;
  // Account for postings capacity and a conservative allowance per map node.
  static constexpr size_t key_bytes =
      sizeof(ExactColumn::value_type) + 6 * sizeof(void *);
  ExactRefLimits exact_limits;
  ExactRefStats exact_stats;
  std::map<const Column *, ExactColumn> exact;
  mutable std::mutex lock;

  struct KeyMask {
    uint32_t first;
    std::vector<uint64_t> words;

    explicit KeyMask(const std::vector<uint32_t> &keys)
        : first(keys.front()),
          words((uint64_t(keys.back()) - first) / 64 + 1) {
      for (auto key : keys) {
        auto i = uint64_t(key) - first;
        words[i / 64] |= uint64_t(1) << (i % 64);
      }
    }

    bool has(uint64_t key) const {
      auto i = key - first;
      return i / 64 < words.size() && (words[i / 64] & (uint64_t(1) << (i % 64)));
    }
  };

  size_t exact_room() const {
    return std::min(exact_limits.bytes - exact_stats.bytes,
                    private_limit - directory_bytes - exact_stats.bytes);
  }

  bool load_exact_keys(const Column &ref, ExactColumn &index,
                       const std::vector<uint32_t> &missing, bool speculative) {
    const auto width = ref.hi - ref.lo + 1;
    const auto key_span = uint64_t(missing.back()) - missing.front() + 1;
    // A speculative cold build must not consume the work reserved for the
    // original access paths. Both still share the same resident byte cap.
    const auto limit = speculative
        ? std::min(exact_limits.build_rows, ExactRefLimits::max_column_rows)
        : exact_limits.build_rows;
    const auto used = speculative
        ? exact_stats.speculative_build_rows
        : exact_stats.build_rows - exact_stats.speculative_build_rows;
    if (width > limit - used ||
        key_span > ExactRefLimits::max_key_span ||
        missing.size() * key_bytes > exact_room())
      return false;

    KeyMask mask(missing);
    // Probe across the mapped column before committing to a whole-column
    // build. Dense values are cheaper to leave on the established scan path.
    const uint64_t samples = std::min<uint64_t>(width, 1024);
    uint64_t hits = 0;
    for (uint64_t i = 0; i < samples; i++) {
      auto entity = ref.lo + (i * width) / samples;
      hits += mask.has(ref.raw(entity)) && ref.has(entity);
    }
    exact_stats.sample_rows += samples;
    if (hits > samples / 32)
      return false;

    // Each populated vector is a complete posting list for one reference,
    // in row order. Keep unpublished vectors local until all rows were read.
    std::vector<Postings> staged(missing.size());
    size_t charged = missing.size() * key_bytes;
    const size_t room = exact_room();
    struct ReadCharge {
      ExactRefStats &stats;
      bool speculative;
      uint64_t visited = 0;
      ~ReadCharge() {
        stats.build_rows += visited;
        if (speculative)
          stats.speculative_build_rows += visited;
      }
    } charge{exact_stats, speculative};
    uint64_t stored = 0;
    ++exact_stats.builds;
    for (uint64_t i = 0; i < width; i++) {
      ++charge.visited;
      auto entity = ref.lo + i;
      auto value = ref.raw(entity);
      if (!mask.has(value) || !ref.has(entity))
        continue;
      auto match = std::lower_bound(missing.begin(), missing.end(), value);
      auto &posting = staged[match - missing.begin()];
      if (stored == ExactRefLimits::max_postings)
        return false;
      if (posting.size() == posting.capacity()) {
        size_t capacity = std::max<size_t>(4, posting.capacity() * 2);
        if ((capacity - posting.capacity()) * sizeof(uint32_t) > room - charged)
          return false;
        auto old = posting.capacity();
        posting.reserve(capacity);
        charged += (posting.capacity() - old) * sizeof(uint32_t);
        if (charged > room)
          return false;
      }
      posting.push_back(static_cast<uint32_t>(i));
      ++stored;
    }
    for (size_t i = 0; i < missing.size(); i++) {
      auto bytes = key_bytes + staged[i].capacity() * sizeof(uint32_t);
      index.emplace(missing[i], std::move(staged[i]));
      exact_stats.bytes += bytes;
    }
    return true;
  }

  bool exact_candidates(const Column &ref, uint64_t lo, uint64_t hi,
                        const std::vector<uint32_t> &keys, Postings &rows,
                        uint64_t max_build_rows = UINT64_MAX,
                        bool speculative = false) {
    const auto width = ref.hi - ref.lo + 1;
    if (keys.size() < ExactRefLimits::min_keys ||
        keys.size() > ExactRefLimits::max_keys ||
        width < exact_limits.min_column_rows ||
        width > ExactRefLimits::max_column_rows)
      return false;

    std::lock_guard<std::mutex> guard(lock);
    auto select = [&] {
      auto existing = exact.find(&ref);
      std::vector<uint32_t> missing;
      missing.reserve(keys.size());
      for (auto key : keys)
        if (existing == exact.end() || !existing->second.count(key))
          missing.push_back(key);

      if (!missing.empty() && (width > max_build_rows || hi - lo + 1 < width / 4 ||
                               missing.size() * key_bytes > exact_room()))
        return false;
      auto &index = exact[&ref];
      if (!missing.empty() && !load_exact_keys(ref, index, missing, speculative))
        return false;

      using Iter = Postings::const_iterator;
      std::vector<std::pair<Iter, Iter>> slices;
      slices.reserve(keys.size());
      size_t count = 0;
      for (auto key : keys) {
        const auto &posting = index.at(key);
        auto first = std::lower_bound(posting.begin(), posting.end(), lo - ref.lo);
        auto last = std::upper_bound(first, posting.end(), hi - ref.lo);
        count += last - first;
        if (count > ExactRefLimits::max_postings || count > (hi - lo + 1) / 4)
          return false;
        if (first != last)
          slices.emplace_back(first, last);
      }
      rows.reserve(count);
      for (auto [first, last] : slices)
        rows.insert(rows.end(), first, last);
      if (missing.empty())
        ++exact_stats.retained_visits;
      else
        ++exact_stats.cold_visits;
      exact_stats.emitted += count;
      return true;
    };

    try {
      if (select())
        return true;
    } catch (const std::bad_alloc &) {
      // A partially published batch contains only complete posting lists.
    }
    ++exact_stats.fallbacks;
    return false;
  }

  size_t directory_bytes = 0;
  std::map<const Column *, std::unique_ptr<RefDirectory>> directories;
  const RefDirectory *directory(const Column &c,
                                const std::vector<uint32_t> &keys) {
    std::lock_guard<std::mutex> guard(lock);
    auto it = directories.find(&c);
    if (it != directories.end())
      return it->second.get();
    uint64_t width = c.hi - c.lo + 1;
    if (width > UINT32_MAX ||
        RefDirectory::bytes(width) > private_limit - directory_bytes - exact_stats.bytes)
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

  template <class F>
  bool emit_exact(const Column &ref, uint64_t lo, uint64_t hi,
                  const std::vector<uint32_t> &keys, F emit,
                  uint64_t max_build_rows = UINT64_MAX,
                  bool speculative = false) {
    Postings rows;
    if (!exact_candidates(ref, lo, hi, keys, rows, max_build_rows, speculative))
      return false;
    std::sort(rows.begin(), rows.end());
    for (auto offset : rows)
      emit(ref.lo + offset);
    return true;
  }

public:
  RefAccess() = default;
  explicit RefAccess(ExactRefLimits limits) : exact_limits(limits) {}

  ExactRefStats stats() const {
    std::lock_guard<std::mutex> guard(lock);
    return exact_stats;
  }

  // A failed speculative exact request must leave the original scan available.
  template <class F>
  bool visit_exact(const Column &ref, uint64_t lo, uint64_t hi,
                   std::vector<uint32_t> keys, uint64_t max_build_rows, F emit) {
    if (keys.empty() || !ref.count || ref.type != 'r' || ref.value_bytes != 4 ||
        !ref.sparse_values.empty())
      return false;
    lo = std::max(lo, ref.lo);
    hi = std::min(hi, ref.hi);
    if (lo > hi)
      return false;
    std::sort(keys.begin(), keys.end());
    keys.erase(std::unique(keys.begin(), keys.end()), keys.end());
    return this->emit_exact(ref, lo, hi, keys, emit, max_build_rows, true);
  }

  // Exact postings emit only matching present references in row order.
  // Scan and legacy bucket fallbacks may emit extra candidates. The caller
  // still checks the datom's presence and all remaining constraints.
  template <class F>
  void visit(const Column &ref, uint64_t lo, uint64_t hi,
             std::vector<uint32_t> keys, F emit) {
    visit(ref, lo, hi, std::move(keys), emit, emit);
  }

  template <class F, class Exact>
  void visit(const Column &ref, uint64_t lo, uint64_t hi,
             std::vector<uint32_t> keys, F emit, Exact emit_exact) {
    if (keys.empty() || !ref.count)
      return;
    lo = std::max(lo, ref.lo);
    hi = std::min(hi, ref.hi);
    if (lo > hi)
      return;

    std::sort(keys.begin(), keys.end());
    keys.erase(std::unique(keys.begin(), keys.end()), keys.end());
    if (this->emit_exact(ref, lo, hi, keys, emit_exact))
      return;
    if (keys.size() > ExactRefLimits::max_keys) {
      for (uint64_t id = lo; id <= hi; id++)
        emit(id);
      return;
    }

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
