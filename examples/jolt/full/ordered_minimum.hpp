#pragma once

#include "ref_access.hpp"
#include <optional>

namespace bulk {
// The reader never builds an index during a query. Files belong to an exact
// immutable source and are published by the separate preparation entry point.
class OrderedMinFiles {
  static constexpr uint64_t magic = 0x314e494d564c5444ull;
  static constexpr uint32_t max_span = 1u << 24;
  static constexpr uint32_t max_list = 256;
  struct Header {
    uint64_t format = magic;
    uint64_t lo = 0, hi = 0, count = 0;
    uint32_t identity_size = 0, kind = 0;
    uint32_t first_key = 0, key_count = 0, row_count = 0;
    uint32_t checksum = 0;
  };
  struct File {
    Mapping mapping;
    Header header;
    size_t data_offset = 0;
    explicit File(const fs::path &path) : mapping(path) {}
  };

  fs::path workspace;
  std::map<const Column *, std::unique_ptr<File>> open;

  static uint32_t checksum(const void *data, size_t bytes,
                           uint32_t hash = 2166136261u) {
    const auto *p = static_cast<const unsigned char *>(data);
    for (size_t i = 0; i < bytes; ++i)
      hash = (hash ^ p[i]) * 16777619u;
    return hash;
  }
  static uint32_t header_hash(const Header &h, std::string_view identity) {
    return checksum(identity.data(), identity.size(),
                    checksum(&h, offsetof(Header, checksum)));
  }
  static std::string identity(const Column &c) {
    if (!c.snapshot_identity.empty())
      return c.name + '|' + c.snapshot_identity;
    if (!c.values.identity.valid || !c.present.identity.valid ||
        (c.type == 's' && !c.strings->identity.valid))
      return {};
    std::ostringstream key;
    key << c.name;
    auto add = [&](const FileIdentity &f) {
      key << '|' << f.device << ':' << f.inode << ':' << f.size << ':'
          << f.mtime_sec << ':' << f.mtime_nsec << ':' << f.ctime_sec << ':'
          << f.ctime_nsec;
    };
    add(c.values.identity);
    add(c.present.identity);
    if (c.type == 's')
      add(c.strings->identity);
    return key.str();
  }
  fs::path path_for(const Column &c, std::string_view key) const {
    std::ostringstream suffix;
    suffix << std::hex << RefDirectory::hash_name(key);
    return workspace / (RefDirectory::encoded_name(c.name) + "-" +
                        suffix.str() + ".omin");
  }
  static size_t payload_size(const Header &h) {
    if (h.kind == 'r')
      return (size_t(h.key_count) * 2 + 1 + h.row_count) * sizeof(uint32_t);
    return sizeof(uint32_t) + size_t(h.row_count) * sizeof(uint64_t);
  }
  const File *find(const Column &c) {
    auto [entry, fresh] = open.try_emplace(&c);
    if (!fresh)
      return entry->second.get();
    const auto key = identity(c);
    if (key.empty())
      return nullptr;
    try {
      auto file = std::make_unique<File>(path_for(c, key));
      const auto &map = file->mapping;
      if (map.size < sizeof(Header))
        return nullptr;
      Header &h = file->header;
      std::memcpy(&h, map.data, sizeof(h));
      if (h.format != magic || h.kind != uint32_t(c.type) || h.lo != c.lo ||
          h.hi != c.hi || h.count != c.count || h.identity_size != key.size() ||
          h.checksum != header_hash(h, key) ||
          h.identity_size > map.size - sizeof(Header) ||
          std::memcmp(map.data + sizeof(Header), key.data(), key.size()))
        return nullptr;
      if (h.kind == 'r') {
        if (!h.key_count || h.key_count > max_span || h.row_count > c.count ||
            uint64_t(h.first_key) + h.key_count > uint64_t(UINT32_MAX) + 1)
          return nullptr;
      } else if (h.key_count || h.row_count != std::min<uint64_t>(prefix_size, c.count)) {
        return nullptr;
      }
      file->data_offset = sizeof(Header) + key.size();
      if (map.size - file->data_offset != payload_size(h))
        return nullptr;
      entry->second = std::move(file);
    } catch (const std::runtime_error &) {
      return nullptr;
    }
    return entry->second.get();
  }
  static const char *payload(const File &file) {
    return file.mapping.data + file.data_offset;
  }
  static uint32_t word(const char *p, size_t offset) {
    uint32_t value;
    std::memcpy(&value, p + offset * sizeof(value), sizeof(value));
    return value;
  }

  template <class Write>
  size_t publish(const Column &c, std::string_view key, Header h, Write emit) const {
    require(key.size() <= UINT32_MAX, "Ordered minimum identity is too large");
    h.identity_size = static_cast<uint32_t>(key.size());
    h.lo = c.lo;
    h.hi = c.hi;
    h.count = c.count;
    h.kind = c.type;
    h.checksum = header_hash(h, key);
    const auto target = path_for(c, key);
    static std::atomic<uint64_t> sequence{0};
    auto stage = target;
    stage += ".tmp-" + std::to_string(::getpid()) + "-" + std::to_string(sequence++);
    try {
      std::ofstream out(stage, std::ios::binary | std::ios::trunc);
      out.exceptions(std::ios::badbit | std::ios::failbit);
      out.write(reinterpret_cast<const char *>(&h), sizeof(h));
      out.write(key.data(), key.size());
      emit(out);
      out.close();
      fs::rename(stage, target);
    } catch (...) {
      std::error_code error;
      fs::remove(stage, error);
      throw;
    }
    return sizeof(Header) + key.size() + payload_size(h);
  }

public:
  static constexpr uint32_t prefix_size = 256;
  struct Posting {
    const char *data = nullptr;
    uint64_t origin = 0;
    uint32_t size = 0;
    uint64_t at(uint32_t i) const { return origin + word(data, i); }
  };

  OrderedMinFiles() {
    if (const char *dir = std::getenv("DATALEVIN_JOLT_ORDERED_MIN_DIR"))
      workspace = dir;
  }
  bool enabled() const { return !workspace.empty(); }
  void ensure_workspace() const {
    require(enabled(), "Set DATALEVIN_JOLT_ORDERED_MIN_DIR for index preparation");
    fs::create_directories(workspace);
  }

  template <class Less>
  std::optional<std::vector<uint64_t>> prefix(const Column &c, Less less) {
    const auto *file = find(c);
    if (!file)
      return std::nullopt;
    const char *p = payload(*file);
    const size_t bytes = file->header.row_count * sizeof(uint64_t);
    if (checksum(p + sizeof(uint32_t), bytes) != word(p, 0))
      return std::nullopt;
    std::vector<uint64_t> rows(file->header.row_count);
    std::memcpy(rows.data(), p + sizeof(uint32_t), bytes);
    for (size_t i = 0; i < rows.size(); ++i)
      if (!c.has(rows[i]) || (i && !less(rows[i - 1], rows[i])))
        return std::nullopt;
    return rows;
  }

  std::optional<Posting> posting(const Column &c, uint64_t key) {
    const auto *file = find(c);
    if (!file)
      return std::nullopt;
    const auto &h = file->header;
    if (key < h.first_key || key - h.first_key >= h.key_count)
      return Posting{};
    const char *p = payload(*file);
    const size_t bucket = key - h.first_key;
    const auto first = word(p, bucket), last = word(p, bucket + 1);
    if (first > last || last > h.row_count || last - first > max_list)
      return std::nullopt;
    const uint32_t bounds[]{static_cast<uint32_t>(key), first, last};
    const auto index_size = h.key_count * size_t(2) + 1;
    const char *rows = p + (index_size + first) * sizeof(uint32_t);
    const auto check = word(p, h.key_count + 1 + bucket);
    // Dense keys deliberately omit their rows and have no proof of absence.
    if (!check || check != checksum(rows, (last - first) * sizeof(uint32_t),
                                   checksum(bounds, sizeof(bounds))))
      return std::nullopt;
    return Posting{rows, c.lo, last - first};
  }

  template <class Less>
  size_t prepare_prefix(const Column &c, Less less) const {
    const auto key = identity(c);
    if (key.empty() || !c.count || (c.type != 's' && c.type != 'l'))
      return 0;
    std::vector<uint64_t> rows;
    rows.reserve(prefix_size);
    uint64_t actual = 0;
    for (uint64_t eid = c.lo; eid <= c.hi; ++eid) {
      if (!c.has(eid))
        continue;
      ++actual;
      if (rows.size() < prefix_size) {
        rows.push_back(eid);
        std::push_heap(rows.begin(), rows.end(), less);
      } else if (less(eid, rows.front())) {
        std::pop_heap(rows.begin(), rows.end(), less);
        rows.back() = eid;
        std::push_heap(rows.begin(), rows.end(), less);
      }
    }
    require(actual == c.count, "Invalid occupancy for ordered minimum");
    std::sort_heap(rows.begin(), rows.end(), less);
    Header h;
    h.row_count = static_cast<uint32_t>(rows.size());
    return publish(c, key, h, [&](std::ofstream &out) {
      const auto bytes = rows.size() * sizeof(uint64_t);
      const auto check = checksum(rows.data(), bytes);
      out.write(reinterpret_cast<const char *>(&check), sizeof(check));
      out.write(reinterpret_cast<const char *>(rows.data()), bytes);
    });
  }

  size_t prepare_reference(const Column &c, size_t budget) const {
    const auto key = identity(c);
    if (!budget || key.empty() || !c.count || c.type != 'r' || c.value_bytes != 4 ||
        c.hi - c.lo >= UINT32_MAX)
      return 0;
    uint32_t lo = UINT32_MAX, hi = 0;
    uint64_t seen = 0;
    for (uint64_t eid = c.lo; eid <= c.hi; ++eid)
      if (c.has(eid)) {
        const uint32_t value = c.raw(eid);
        lo = std::min(lo, value);
        hi = std::max(hi, value);
        ++seen;
      }
    require(seen == c.count, "Invalid occupancy for ordered minimum witness");
    if (uint64_t(hi) - lo >= max_span)
      return 0;
    const size_t span = uint64_t(hi) - lo + 1;
    const size_t fixed = sizeof(Header) + key.size() +
        (span * 2 + 1) * sizeof(uint32_t);
    if (fixed > budget)
      return 0;
    std::vector<uint32_t> counts(span);
    for (uint64_t eid = c.lo; eid <= c.hi; ++eid)
      if (c.has(eid)) {
        auto &count = counts[c.raw(eid) - lo];
        if (count <= max_list)
          ++count;
      }
    std::vector<uint32_t> offsets(span + 1), checksums(span);
    for (size_t i = 0; i < span; ++i)
      offsets[i + 1] = offsets[i] + (counts[i] <= max_list ? counts[i] : 0);
    if (!offsets.back() || offsets.back() > (budget - fixed) / sizeof(uint32_t))
      return 0;
    std::vector<uint32_t> rows(offsets.back());
    auto cursor = offsets;
    for (uint64_t eid = c.lo; eid <= c.hi; ++eid)
      if (c.has(eid)) {
        const auto i = c.raw(eid) - lo;
        if (counts[i] <= max_list)
          rows[cursor[i]++] = static_cast<uint32_t>(eid - c.lo);
      }
    for (size_t i = 0; i < span; ++i)
      if (counts[i] <= max_list) {
        const uint32_t bounds[]{static_cast<uint32_t>(lo + i), offsets[i], offsets[i + 1]};
        checksums[i] = checksum(rows.data() + offsets[i], counts[i] * sizeof(uint32_t),
                                checksum(bounds, sizeof(bounds)));
      }
    Header h;
    h.first_key = lo;
    h.key_count = static_cast<uint32_t>(span);
    h.row_count = offsets.back();
    return publish(c, key, h, [&](std::ofstream &out) {
      for (const auto *part : {&offsets, &checksums, &rows})
        out.write(reinterpret_cast<const char *>(part->data()), part->size() * sizeof(uint32_t));
    });
  }
};
} // namespace bulk
