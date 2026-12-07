#pragma once
#include "columns.hpp"
#include <algorithm>
#include <array>
#include <atomic>
#include <memory>
#include <mutex>
#include <cstdlib>
#include <cstdio>
#include <sstream>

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
  static constexpr uint32_t buckets_per_check = 64;
  static constexpr uint32_t rows_per_check = 2048;
  static constexpr size_t offset_checks = buckets / buckets_per_check;
  static constexpr size_t row_checks = tile_rows / rows_per_check;
  static constexpr size_t checks_per_tile = offset_checks + row_checks;
  struct Header {
    char magic[8];
    uint32_t version, header_bytes, snapshot_identity_size, reserved;
    uint64_t name_hash, snapshot_hash, lo, hi, count, width, offsets_count, rows_count;
    uint64_t payload_offset, rows_offset, checksums_offset;
    FileIdentity values, presence;
  };
  std::vector<uint32_t> offsets;
  std::vector<uint16_t> rows;
  std::vector<uint64_t> checksums;
  std::unique_ptr<Mapping> mapped;
  const uint32_t *read_offsets = nullptr;
  const uint16_t *read_rows = nullptr;
  const uint64_t *read_checksums = nullptr;
  size_t read_row_count = 0;
  std::unique_ptr<std::atomic<uint8_t>[]> validated;
  size_t validated_count = 0;
  mutable std::mutex validation_lock;
  fs::path index_path;
  bool persistent = false;
  bool page_format = true;
  static uint64_t align_up(uint64_t value, uint64_t alignment) {
    return (value + alignment - 1) & ~(alignment - 1);
  }
  static size_t bytes(uint64_t width) {
    auto tiles = (width + tile_rows - 1) / tile_rows;
    return width * sizeof(uint16_t) + tiles * ((buckets + 1) * sizeof(uint32_t) +
        checks_per_tile * (sizeof(uint64_t) + sizeof(std::atomic<uint8_t>)));
  }
  static uint64_t hash_name(std::string_view name) {
    uint64_t hash = 1469598103934665603ull;
    for (unsigned char ch : name) {
      hash ^= ch;
      hash *= 1099511628211ull;
    }
    return hash;
  }
  static uint64_t hash_snapshot(const Column &c) {
    uint64_t hash = 1469598103934665603ull;
    auto add = [&](uint64_t value) {
      for (unsigned i = 0; i < 8; ++i) {
        hash ^= static_cast<uint8_t>(value >> (i * 8));
        hash *= 1099511628211ull;
      }
    };
    if (!c.snapshot_identity.empty()) {
      for (unsigned char ch : c.snapshot_identity) {
        hash ^= ch;
        hash *= 1099511628211ull;
      }
    } else {
      for (const auto *identity : {&c.values.identity, &c.present.identity}) {
        add(identity->device); add(identity->inode); add(identity->size);
        add(static_cast<uint64_t>(identity->mtime_sec)); add(identity->mtime_nsec);
        add(static_cast<uint64_t>(identity->ctime_sec)); add(identity->ctime_nsec);
      }
    }
    return hash;
  }
  static uint64_t checksum(const uint32_t *offset, size_t n_offsets,
                           const uint16_t *row, size_t n_rows) {
    uint64_t hash = 1469598103934665603ull;
    auto mix = [&](const unsigned char *p, size_t n) {
      for (size_t i = 0; i < n; ++i) {
        hash ^= p[i];
        hash *= 1099511628211ull;
      }
    };
    mix(reinterpret_cast<const unsigned char *>(offset), n_offsets * sizeof(uint32_t));
    mix(reinterpret_cast<const unsigned char *>(row), n_rows * sizeof(uint16_t));
    return hash;
  }
  static std::string encoded_name(std::string_view name) {
    constexpr char hex[] = "0123456789abcdef";
    std::string encoded;
    for (unsigned char ch : name) {
      encoded.push_back(hex[ch >> 4]);
      encoded.push_back(hex[ch & 15]);
    }
    return encoded;
  }
  static bool same_identity(const FileIdentity &a, const FileIdentity &b) {
    return a.valid && b.valid && a.device == b.device && a.inode == b.inode &&
        a.size == b.size && a.mtime_sec == b.mtime_sec &&
        a.mtime_nsec == b.mtime_nsec && a.ctime_sec == b.ctime_sec &&
        a.ctime_nsec == b.ctime_nsec;
  }
  bool load(const Column &c, const fs::path &path, size_t n_offsets,
            size_t tiles, bool pages) {
    auto candidate = std::make_unique<Mapping>(path);
    if (candidate->size < sizeof(Header))
      return false;
    Header header{};
    std::memcpy(&header, candidate->data, sizeof(header));
    const char magic[8] = {'D', 'L', 'V', 'R', 'D', 'I', pages ? '2' : '1', '\0'};
    const auto width = c.hi - c.lo + 1;
    const auto expected_identity_size = c.snapshot_identity.size();
    const auto expected_payload = align_up(sizeof(Header) + expected_identity_size, 8);
    const auto expected_rows = expected_payload + n_offsets * sizeof(uint32_t);
    const auto expected_checksums = align_up(expected_rows + width * sizeof(uint16_t), 8);
    const auto n_checks = tiles * (pages ? checks_per_tile : 1);
    const auto expected_size = expected_checksums + n_checks * sizeof(uint64_t);
    if (std::memcmp(header.magic, magic, sizeof(magic)) || header.version != (pages ? 2u : 1u) ||
        header.header_bytes != sizeof(Header) || header.name_hash != hash_name(c.name) ||
        header.snapshot_hash != hash_snapshot(c) ||
        header.lo != c.lo || header.hi != c.hi || header.count != c.count ||
        header.width != width || header.offsets_count != n_offsets ||
        header.rows_count != width ||
        header.snapshot_identity_size != expected_identity_size ||
        header.payload_offset != expected_payload || header.rows_offset != expected_rows ||
        header.checksums_offset != expected_checksums || candidate->size != expected_size ||
        candidate->size < sizeof(Header) + expected_identity_size ||
        header.snapshot_identity_size != c.snapshot_identity.size() ||
        (c.snapshot_identity.size() &&
         std::memcmp(candidate->data + sizeof(Header), c.snapshot_identity.data(),
                     c.snapshot_identity.size())) ||
        (c.snapshot_identity.empty() &&
         (!same_identity(header.values, c.values.identity) ||
          !same_identity(header.presence, c.present.identity))))
      return false;
    auto states = std::make_unique<std::atomic<uint8_t>[]>(n_checks);
    for (size_t i = 0; i < n_checks; ++i)
      states[i].store(0, std::memory_order_relaxed);
    mapped = std::move(candidate);
    auto *payload = reinterpret_cast<const unsigned char *>(mapped->data + expected_payload);
    read_offsets = reinterpret_cast<const uint32_t *>(payload);
    read_rows = reinterpret_cast<const uint16_t *>(mapped->data + expected_rows);
    read_checksums = reinterpret_cast<const uint64_t *>(mapped->data + expected_checksums);
    read_row_count = width;
    validated_count = tiles;
    validated = std::move(states);
    page_format = pages;
    return true;
  }
  void persist(const Column &c, size_t n_offsets) {
    if (index_path.empty() || (c.snapshot_identity.empty() &&
        (!c.values.identity.valid || !c.present.identity.valid)))
      return;
    try {
      fs::create_directories(index_path.parent_path());
      Header header{};
      const char magic[8] = {'D', 'L', 'V', 'R', 'D', 'I', '2', '\0'};
      std::memcpy(header.magic, magic, sizeof(magic));
      header.version = 2;
      header.header_bytes = sizeof(Header);
      require(c.snapshot_identity.size() <= UINT32_MAX,
              "Reference snapshot identity is too long");
      header.snapshot_identity_size = static_cast<uint32_t>(c.snapshot_identity.size());
      header.name_hash = hash_name(c.name);
      header.snapshot_hash = hash_snapshot(c);
      header.lo = c.lo;
      header.hi = c.hi;
      header.count = c.count;
      header.width = c.hi - c.lo + 1;
      header.offsets_count = n_offsets;
      header.rows_count = rows.size();
      header.payload_offset = align_up(sizeof(Header) + c.snapshot_identity.size(), 8);
      header.rows_offset = header.payload_offset + n_offsets * sizeof(uint32_t);
      header.checksums_offset = align_up(header.rows_offset + rows.size() * sizeof(uint16_t), 8);
      header.values = c.values.identity;
      header.presence = c.present.identity;
      static std::atomic<uint64_t> sequence{0};
      auto temp = index_path;
      temp += ".tmp-" + std::to_string(::getpid()) + "-" +
          std::to_string(sequence.fetch_add(1, std::memory_order_relaxed));
      int fd = ::open(temp.c_str(), O_WRONLY | O_CREAT | O_EXCL, 0600);
      if (fd < 0)
        return;
      auto write_all = [&](const char *data, size_t size) {
        while (size) {
          const auto written = ::write(fd, data, size);
          if (written <= 0)
            return false;
          data += written;
          size -= static_cast<size_t>(written);
        }
        return true;
      };
      std::array<char, 8> padding{};
      auto written = sizeof(Header) + c.snapshot_identity.size();
      bool ok = write_all(reinterpret_cast<const char *>(&header), sizeof(header)) &&
          write_all(c.snapshot_identity.data(), c.snapshot_identity.size());
      if (ok && header.payload_offset > written)
        ok = write_all(padding.data(), header.payload_offset - written);
      if (ok)
        ok = write_all(reinterpret_cast<const char *>(offsets.data()),
                       offsets.size() * sizeof(uint32_t));
      if (ok)
        ok = write_all(reinterpret_cast<const char *>(rows.data()),
                       rows.size() * sizeof(uint16_t));
      written = header.rows_offset + rows.size() * sizeof(uint16_t);
      if (ok && header.checksums_offset > written)
        ok = write_all(padding.data(), header.checksums_offset - written);
      if (ok)
        ok = write_all(reinterpret_cast<const char *>(checksums.data()),
                       checksums.size() * sizeof(uint64_t));
      if (ok && ::fsync(fd) != 0)
        ok = false;
      if (::close(fd) != 0)
        ok = false;
      if (!ok) {
        fs::remove(temp);
        return;
      }
      std::error_code error;
      fs::rename(temp, index_path, error);
      if (error) {
        fs::remove(temp);
        return;
      }
    } catch (...) {
      // The mapped accelerator is optional; keep the complete in-memory index.
    }
  }
  explicit RefDirectory(const Column &c, const fs::path &workspace = {}) {
    auto width = c.hi - c.lo + 1;
    auto tiles = (width + tile_rows - 1) / tile_rows;
    std::ostringstream snapshot;
    snapshot << std::hex << hash_snapshot(c);
    index_path = workspace.empty() ? fs::path{} :
        workspace / (encoded_name(c.name) + "-" + snapshot.str() + ".rdi2");
    persistent = !index_path.empty() && (!c.snapshot_identity.empty() ||
        (c.values.identity.valid && c.present.identity.valid));
    if (!persistent)
      index_path.clear();
    const size_t n_offsets = tiles * (buckets + 1);
    if (persistent) {
      // Use a distinct filename so both formats can coexist for this snapshot.
      try {
        if (load(c, index_path, n_offsets, tiles, true))
          return;
      } catch (const std::exception &) {
        // A missing or unusable accelerator is optional.
      }
      auto legacy = index_path;
      legacy.replace_extension(".rdi");
      try {
        if (load(c, legacy, n_offsets, tiles, false))
          return;
      } catch (const std::exception &) {
        // Rebuild below.
      }
    }
    offsets.resize(n_offsets);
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
    if (persistent) {
      checksums.resize(tiles * checks_per_tile);
      for (size_t t = 0; t < tiles; ++t) {
        const auto *block = offsets.data() + t * (buckets + 1);
        const size_t start = t * tile_rows;
        const auto width = std::min<size_t>(tile_rows, rows.size() - start);
        auto *checks = checksums.data() + t * checks_per_tile;
        for (size_t part = 0; part < offset_checks; ++part)
          checks[part] = checksum(block + part * buckets_per_check,
                                  buckets_per_check + 1, nullptr, 0);
        for (size_t page = 0; page * rows_per_check < width; ++page) {
          const auto at = page * rows_per_check;
          checks[offset_checks + page] = checksum(
              nullptr, 0, rows.data() + start + at,
              std::min<size_t>(rows_per_check, width - at));
        }
      }
      persist(c, offsets.size());
    }
    read_offsets = offsets.data();
    read_rows = rows.data();
    read_checksums = checksums.empty() ? nullptr : checksums.data();
    read_row_count = rows.size();
  }

  struct Corrupt : std::runtime_error { using std::runtime_error::runtime_error; };
  bool mapped_file() const { return bool(mapped); }
  void validate_legacy(size_t tile) const {
    if (validated[tile].load(std::memory_order_acquire))
      return;
    std::lock_guard<std::mutex> guard(validation_lock);
    if (validated[tile].load(std::memory_order_relaxed))
      return;
    const auto *block = read_offsets + tile * (buckets + 1);
    const auto first = block[0], last = block[buckets];
    const auto start = uint64_t(tile) * tile_rows;
    const auto width = start < read_row_count
        ? std::min<uint64_t>(tile_rows, read_row_count - start) : 0;
    bool valid = tile < validated_count && first <= last && last <= read_row_count &&
        checksum(block, buckets + 1, read_rows + first, last - first) == read_checksums[tile];
    if (valid)
      for (uint32_t b = 0; b < buckets; ++b) {
        if (block[b] > block[b + 1] || block[b + 1] > last) {
          valid = false;
          break;
        }
        for (uint32_t i = block[b]; i < block[b + 1]; ++i)
          if (read_rows[i] >= width) {
            valid = false;
            break;
          }
        if (!valid)
          break;
      }
    if (!valid)
      throw Corrupt("Invalid mapped reference directory");
    validated[tile].store(1, std::memory_order_release);
  }
  template <class Verify>
  void validate_part(size_t position, Verify verify) const {
    auto state = validated[position].load(std::memory_order_acquire);
    if (state == 1)
      return;
    if (!state) {
      std::lock_guard<std::mutex> guard(validation_lock);
      state = validated[position].load(std::memory_order_relaxed);
      if (!state) {
        state = verify() ? 1 : 2;
        validated[position].store(state, std::memory_order_release);
      }
    }
    if (state == 2)
      throw Corrupt("Invalid mapped reference directory page");
  }

  void validate_pages(size_t tile, const std::vector<uint32_t> &selected) const {
    const auto start = tile * tile_rows;
    const auto width = std::min<size_t>(tile_rows, read_row_count - start);
    const auto base = tile * checks_per_tile;
    const auto *block = read_offsets + tile * (buckets + 1);
    for (auto bucket : selected) {
      const auto part = bucket / buckets_per_check;
      validate_part(base + part, [&] {
        const auto *slice = block + part * buckets_per_check;
        return slice[0] >= start && slice[buckets_per_check] <= start + width &&
            std::is_sorted(slice, slice + buckets_per_check + 1) &&
            checksum(slice, buckets_per_check + 1, nullptr, 0) ==
                read_checksums[base + part];
      });
      if (block[bucket] == block[bucket + 1])
        continue;
      const auto first = (block[bucket] - start) / rows_per_check;
      const auto last = (block[bucket + 1] - 1 - start) / rows_per_check;
      for (auto page = first; page <= last; ++page) {
        const auto position = base + offset_checks + page;
        validate_part(position, [&] {
          const auto at = page * rows_per_check;
          const auto *data = read_rows + start + at;
          const auto n = std::min<size_t>(rows_per_check, width - at);
          return checksum(nullptr, 0, data, n) == read_checksums[position] &&
              std::all_of(data, data + n, [&](auto row) { return row < width; });
        });
      }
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
    // Preflight every selected slice across all tiles before emitting any
    // rows, so a damaged late page falls back without duplicate candidates.
    if (mapped_file()) {
      for (size_t t = first; t <= last; ++t) {
        if (page_format)
          validate_pages(t, selected);
        else
          validate_legacy(t);
      }
    }
    for (size_t t = first; t <= last; t++) {
      auto origin = c.lo + t * tile_rows;
      auto counts = read_offsets + t * (buckets + 1);
      for (auto b : selected)
        for (size_t i = counts[b]; i < counts[b + 1]; i++) {
          auto id = origin + read_rows[i];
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
  size_t mapped_directory_bytes = 0, built_directory_bytes = 0;
  std::map<const Column *, std::unique_ptr<RefDirectory>> directories;
  fs::path index_workspace() const {
    const char *path = std::getenv("DATALEVIN_JOLT_REF_INDEX_DIR");
    return path && *path ? fs::path(path) : fs::path{};
  }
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
      built = std::make_unique<RefDirectory>(c, index_workspace());
    } catch (const std::bad_alloc &) {
      return nullptr;
    }
    auto inserted = directories.emplace(&c, std::move(built));
    const auto bytes = RefDirectory::bytes(width);
    directory_bytes += bytes;
    if (inserted.first->second->mapped_file())
      mapped_directory_bytes += bytes;
    else
      built_directory_bytes += bytes;
    if (std::getenv("DATALEVIN_JOLT_REF_INDEX_TRACE"))
      std::fprintf(stderr, "JOLT-REF-INDEX %s %s %zu\n", c.name.c_str(),
                   inserted.first->second->mapped_file() ? "mapped" : "built", bytes);
    return inserted.first->second.get();
  }
  struct ZoneSummary {
    std::vector<Zone> owned;
    std::unique_ptr<Mapping> mapped;
    const Zone *data = nullptr;
    size_t count = 0;
    size_t size() const { return count; }
    const Zone &operator[](size_t i) const { return data[i]; }
    bool mapped_file() const { return bool(mapped); }
  };
  struct ZoneHeader {
    char magic[8];
    uint32_t version, header_bytes, identity_size, reserved;
    uint64_t name_hash, snapshot_hash, lo, hi, width, zone_size, zone_count;
    uint64_t payload_offset, payload_bytes, payload_checksum;
    FileIdentity values, presence;
  };
  size_t mapped_zone_bytes = 0, built_zone_bytes = 0;
  static uint64_t zone_checksum(const char *data, size_t size) {
    uint64_t hash = 1469598103934665603ull;
    for (size_t i = 0; i < size; ++i) {
      hash ^= static_cast<unsigned char>(data[i]);
      hash *= 1099511628211ull;
    }
    return hash;
  }
  std::unique_ptr<ZoneSummary> load_zones(const Column &c,
                                          const fs::path &path,
                                          uint64_t width,
                                          size_t zone_count) {
    auto candidate = std::make_unique<Mapping>(path);
    if (candidate->size < sizeof(ZoneHeader))
      return {};
    ZoneHeader header{};
    std::memcpy(&header, candidate->data, sizeof(header));
    const char magic[8] = {'D', 'L', 'V', 'Z', 'O', 'N', '1', '\0'};
    const auto identity_size = c.snapshot_identity.size();
    const auto payload_offset = RefDirectory::align_up(sizeof(ZoneHeader) + identity_size, 8);
    const auto payload_bytes = uint64_t(zone_count) * sizeof(Zone);
    if (std::memcmp(header.magic, magic, sizeof(magic)) || header.version != 1 ||
        header.header_bytes != sizeof(ZoneHeader) ||
        header.identity_size != identity_size ||
        header.payload_offset != payload_offset || header.payload_bytes != payload_bytes ||
        candidate->size != payload_offset + payload_bytes ||
        candidate->size < sizeof(ZoneHeader) + identity_size ||
        header.name_hash != RefDirectory::hash_name(c.name) ||
        header.snapshot_hash != RefDirectory::hash_snapshot(c) ||
        header.lo != c.lo || header.hi != c.hi || header.width != width ||
        header.zone_size != bulk::zone_size || header.zone_count != zone_count ||
        (identity_size &&
         std::memcmp(candidate->data + sizeof(ZoneHeader), c.snapshot_identity.data(),
                     identity_size)) ||
        (identity_size == 0 &&
         (!RefDirectory::same_identity(header.values, c.values.identity) ||
          !RefDirectory::same_identity(header.presence, c.present.identity))) ||
        header.payload_checksum != zone_checksum(candidate->data + payload_offset,
                                                  payload_bytes))
      return {};
    auto *zones = reinterpret_cast<const Zone *>(candidate->data + payload_offset);
    for (size_t i = 0; i < zone_count; ++i)
      if ((zones[i].low == UINT64_MAX && zones[i].high != 0) ||
          (zones[i].low != UINT64_MAX && zones[i].low > zones[i].high))
        return {};
    auto result = std::make_unique<ZoneSummary>();
    result->mapped = std::move(candidate);
    result->data = zones;
    result->count = zone_count;
    return result;
  }
  void persist_zones(const Column &c, const fs::path &path, uint64_t width,
                     const std::vector<Zone> &zones) {
    try {
      fs::create_directories(path.parent_path());
      ZoneHeader header{};
      const char magic[8] = {'D', 'L', 'V', 'Z', 'O', 'N', '1', '\0'};
      std::memcpy(header.magic, magic, sizeof(magic));
      header.version = 1;
      header.header_bytes = sizeof(ZoneHeader);
      require(c.snapshot_identity.size() <= UINT32_MAX,
              "Zone snapshot identity is too long");
      header.identity_size = static_cast<uint32_t>(c.snapshot_identity.size());
      header.name_hash = RefDirectory::hash_name(c.name);
      header.snapshot_hash = RefDirectory::hash_snapshot(c);
      header.lo = c.lo;
      header.hi = c.hi;
      header.width = width;
      header.zone_size = bulk::zone_size;
      header.zone_count = zones.size();
      header.payload_offset = RefDirectory::align_up(sizeof(ZoneHeader) +
                                                       c.snapshot_identity.size(), 8);
      header.payload_bytes = zones.size() * sizeof(Zone);
      header.payload_checksum = zone_checksum(
          reinterpret_cast<const char *>(zones.data()), header.payload_bytes);
      header.values = c.values.identity;
      header.presence = c.present.identity;
      static std::atomic<uint64_t> sequence{0};
      auto temp = path;
      temp += ".tmp-" + std::to_string(::getpid()) + "-" +
          std::to_string(sequence.fetch_add(1, std::memory_order_relaxed));
      int fd = ::open(temp.c_str(), O_WRONLY | O_CREAT | O_EXCL, 0600);
      if (fd < 0)
        return;
      auto write_all = [&](const char *data, size_t size) {
        while (size) {
          const auto written = ::write(fd, data, size);
          if (written <= 0)
            return false;
          data += written;
          size -= static_cast<size_t>(written);
        }
        return true;
      };
      std::array<char, 8> padding{};
      auto written = sizeof(ZoneHeader) + c.snapshot_identity.size();
      bool ok = write_all(reinterpret_cast<const char *>(&header), sizeof(header)) &&
          write_all(c.snapshot_identity.data(), c.snapshot_identity.size());
      if (ok && header.payload_offset > written)
        ok = write_all(padding.data(), header.payload_offset - written);
      if (ok)
        ok = write_all(reinterpret_cast<const char *>(zones.data()), header.payload_bytes);
      if (ok && ::fsync(fd) != 0)
        ok = false;
      if (::close(fd) != 0)
        ok = false;
      if (!ok) {
        fs::remove(temp);
        return;
      }
      std::error_code error;
      fs::rename(temp, path, error);
      if (error)
        fs::remove(temp);
    } catch (...) {
      // Range summaries are optional and can always be rebuilt from the column.
    }
  }
  fs::path zone_path(const Column &c) const {
    const auto workspace = index_workspace();
    if (workspace.empty() || (c.snapshot_identity.empty() &&
        (!c.values.identity.valid || !c.present.identity.valid)))
      return {};
    std::ostringstream identity;
    identity << std::hex << RefDirectory::hash_snapshot(c);
    return workspace / (RefDirectory::encoded_name(c.name) + "-" +
                        identity.str() + ".zone");
  }
  std::map<const Column *, std::unique_ptr<ZoneSummary>> summaries;
  const ZoneSummary &zones(const Column &c) {
    std::lock_guard<std::mutex> guard(lock);
    auto found = summaries.find(&c);
    if (found != summaries.end())
      return *found->second;
    const auto width = c.hi - c.lo + 1;
    const auto count = (width + zone_size - 1) / zone_size;
    const auto path = zone_path(c);
    if (!path.empty()) {
      try {
        if (auto loaded = load_zones(c, path, width, count)) {
          mapped_zone_bytes += count * sizeof(Zone);
          if (std::getenv("DATALEVIN_JOLT_REF_INDEX_TRACE"))
            std::fprintf(stderr, "JOLT-ZONE-SUMMARY %s mapped %zu\n",
                         c.name.c_str(), size_t(count * sizeof(Zone)));
          return *summaries.emplace(&c, std::move(loaded)).first->second;
        }
      } catch (...) {
        // Missing, stale or malformed files are rebuilt below.
      }
    }
    auto built = std::make_unique<ZoneSummary>();
    built->owned.resize(count);
    for (size_t n = 0; n < built->owned.size(); n++) {
      auto &z = built->owned[n];
      const uint64_t limit = std::min(width, (n + 1) * zone_size);
      for (uint64_t offset = n * zone_size; offset < limit; offset++) {
        const auto entity = c.lo + offset;
        if (c.has(entity)) {
          const auto ref = c.raw(entity);
          if (!ref)
            continue;
          z.low = std::min(z.low, ref);
          z.high = std::max(z.high, ref);
        }
      }
    }
    built->data = built->owned.data();
    built->count = built->owned.size();
    if (!path.empty())
      persist_zones(c, path, width, built->owned);
    built_zone_bytes += count * sizeof(Zone);
    if (std::getenv("DATALEVIN_JOLT_REF_INDEX_TRACE"))
      std::fprintf(stderr, "JOLT-ZONE-SUMMARY %s built %zu\n",
                   c.name.c_str(), size_t(count * sizeof(Zone)));
    return *summaries.emplace(&c, std::move(built)).first->second;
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

  // Prebuild every eligible reference directory before timed queries. With a
  // configured workspace, this also atomically publishes reusable mappings.
  size_t prepare(const Column &column) {
    if (column.type != 'r' || !column.count || !column.sparse_values.empty())
      return 0;
    const auto before = directory_bytes;
    (void)directory(column, {});
    return directory_bytes - before;
  }
  size_t mapped_bytes() const { return mapped_directory_bytes; }
  size_t built_bytes() const { return built_directory_bytes; }
  size_t mapped_zone_summary_bytes() const { return mapped_zone_bytes; }
  size_t built_zone_summary_bytes() const { return built_zone_bytes; }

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
    visit(ref, lo, hi, std::move(keys), emit, emit_exact,
          [&](uint64_t begin, uint64_t end) {
            for (auto id = begin; id < end; ++id)
              emit(id);
          });
  }

  template <class F, class Exact, class Scan>
  void visit(const Column &ref, uint64_t lo, uint64_t hi,
             std::vector<uint32_t> keys, F emit, Exact emit_exact, Scan scan) {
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
      scan(lo, hi + 1);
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
      try {
        index->visit(ref, lo, hi, keys, emit);
      } catch (const RefDirectory::Corrupt &) {
        // An invalid mapped accelerator is never allowed to lose candidates.
        for (auto [start, end] : ranges)
          scan(start, end);
      }
    } else {
      for (auto [start, end] : ranges)
        scan(start, end);
    }
  }
};
} // namespace bulk
