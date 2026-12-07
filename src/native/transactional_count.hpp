// Read only the numeric AVE fields used by this count under the caller's LMDB snapshot.
#pragma once
#include <charconv>

namespace {
using CountCursor = std::unique_ptr<MDB_cursor, decltype(&mdb_cursor_close)>;

uint64_t ave_component(std::string_view digits) {
  uint64_t value = 0;
  const char *end = digits.data() + digits.size();
  auto parsed = std::from_chars(digits.data(), end, value);
  require(parsed.ec == std::errc{} && parsed.ptr == end, "Invalid numeric AVE component");
  return value ^ (uint64_t{1} << 63);
}

template <typename F>
void numeric_facts(MDB_cursor *cursor, const std::string &prefix, F consume) {
  MDB_val key{prefix.size(), const_cast<char *>(prefix.data())}, value{};
  int rc = mdb_cursor_get(cursor, &key, &value, MDB_SET_RANGE);
  while (!rc) {
    std::string_view bytes(static_cast<const char *>(key.mv_data), key.mv_size);
    if (!bytes.starts_with(prefix)) break;
    bytes.remove_prefix(prefix.size());
    require(bytes.size() == 40, "Invalid numeric AVE key width");
    consume(ave_component(bytes.substr(20)), ave_component(bytes.substr(0, 20)));
    rc = mdb_cursor_get(cursor, &key, &value, MDB_NEXT);
  }
  require(rc == 0 || rc == MDB_NOTFOUND, mdb_strerror(rc));
}

struct CountField {
  std::string values, presence;

  std::unique_ptr<Column> load(MDB_cursor *cursor, const std::string &prefix,
                               const std::string &attribute, char type) {
    uint64_t first = UINT64_MAX, last = 0, count = 0;
    numeric_facts(cursor, prefix, [&](uint64_t e, uint64_t) {
      first = std::min(first, e);
      last = std::max(last, e);
      ++count;
    });
    uint64_t span = count ? last - first + 1 : 0;
    require(!count || last <= INT64_MAX, "Invalid entity ID in numeric AVE key");
    if (span > SIZE_MAX / 8 || (span > 4096 && (span - 1) / 16 >= count)) {
      // Avoid padding columns across gaps in the original entity IDs.
      std::vector<std::pair<uint64_t, uint64_t>> rows;
      rows.reserve(count);
      numeric_facts(cursor, prefix, [&](uint64_t e, uint64_t v) { rows.emplace_back(e, v); });
      std::sort(rows.begin(), rows.end());
      require(std::adjacent_find(rows.begin(), rows.end(), [](const auto &a, const auto &b) {
                return a.first == b.first;
              }) == rows.end(), "Multiple values for cardinality-one field");
      return std::make_unique<Column>(attribute, type, std::move(rows));
    }
    values.resize(span * 8);
    presence.resize(span / 8 + (span % 8 != 0));
    numeric_facts(cursor, prefix, [&](uint64_t e, uint64_t raw) {
      size_t pos = e - first;
      unsigned char bit = 1U << (pos % 8);
      auto &byte = presence[pos / 8];
      require(!(static_cast<unsigned char>(byte) & bit), "Multiple values for cardinality-one field");
      byte = static_cast<char>(static_cast<unsigned char>(byte) | bit);
      std::memcpy(values.data() + pos * 8, &raw, sizeof(raw));
    });
    BlobSource source([this](std::string_view name) -> std::string_view {
      return name == "0.v" ? values : presence;
    });
    return std::make_unique<Column>(source, 0, attribute, type, 8,
                                    count ? first : 0, last, count);
  }
};
} // namespace

extern "C" const char *dtlv_count_ave(MDB_txn *txn, MDB_dbi dbi,
                                      const char *attributes, const char *plan) {
  try {
    MDB_cursor *raw = nullptr;
    int rc = mdb_cursor_open(txn, dbi, &raw);
    require(rc == 0, mdb_strerror(rc));
    CountCursor cursor(raw, mdb_cursor_close);
    std::map<std::string, CountField> fields;
    Store store;
    std::istringstream specs(attributes);
    std::string name, prefix;
    char type;
    while (specs >> name) {
      require(bool(specs >> type >> prefix) && (type == 'l' || type == 'r'), "Invalid count attribute");
      auto field = fields[name].load(cursor.get(), prefix, name, type);
      store.columns.emplace(name, std::move(field));
    }
    result = std::to_string(stats_count(store, plan));
  } catch (const std::exception &e) {
    result = "!" + std::string(e.what());
  }
  return result.c_str();
}
