// Persistent reference-range summaries: snapshot, corruption and concurrency.
#include "query.cpp"
#include <cassert>
#include <fstream>
#include <thread>

namespace {
using namespace bulk;
constexpr uint64_t base = 5000, width = 2048;
const std::vector<uint32_t> keys = [] {
  std::vector<uint32_t> out{10, 100};
  for (uint32_t i = 0; i < 31; ++i)
    out.push_back(1000 + i);
  std::sort(out.begin(), out.end());
  return out;
}();

void write_column(const fs::path &dir, const std::vector<uint32_t> &values,
                  const std::vector<bool> &present) {
  std::ofstream raw(dir / "0.v", std::ios::binary | std::ios::trunc);
  raw.write(reinterpret_cast<const char *>(values.data()),
            values.size() * sizeof(uint32_t));
  std::vector<unsigned char> bits((values.size() + 7) / 8);
  for (size_t i = 0; i < present.size(); ++i)
    if (present[i])
      bits[i >> 3] |= 1u << (i & 7);
  std::ofstream bitmap(dir / "0.b", std::ios::binary | std::ios::trunc);
  bitmap.write(reinterpret_cast<const char *>(bits.data()), bits.size());
}

struct Receipt {
  std::vector<uint64_t> matches;
  size_t built = 0, mapped = 0;
};
Receipt query_file(const fs::path &dir, const std::string &name = ":fact/ref") {
  Column column(BlobSource(dir), 0, name, 'r', 4, base, base + width - 1,
                width);
  RefAccess access;
  std::vector<uint64_t> rows;
  access.visit(column, base, base + width - 1, keys,
               [&](uint64_t id) { rows.push_back(id); });
  Receipt result;
  for (auto id : rows)
    if (column.has(id) &&
        std::binary_search(keys.begin(), keys.end(), column.raw(id)))
      result.matches.push_back(id);
  result.built = access.built_zone_summary_bytes();
  result.mapped = access.mapped_zone_summary_bytes();
  return result;
}
std::vector<uint32_t> ordinary_values() {
  std::vector<uint32_t> values(width);
  values[0] = 10;  // absent backing value must not define the zone range
  values[1] = 10;
  values[1024] = 100;
  values[1025] = 100;
  return values;
}
std::vector<bool> ordinary_presence() {
  std::vector<bool> present(width, true);
  present[0] = false;
  present[1024] = false;
  return present;
}
} // namespace

int main() {
  auto root = fs::temp_directory_path() /
      ("dtlv-zone-summary-" + std::to_string(::getpid()));
  auto source = root / "columns";
  auto workspace = root / "indexes";
  fs::create_directories(source);
  ::setenv("DATALEVIN_JOLT_REF_INDEX_DIR", workspace.c_str(), 1);
  auto expected = std::vector<uint64_t>{base + 1, base + 1025};
  auto values = ordinary_values();
  auto present = ordinary_presence();
  write_column(source, values, present);
  const size_t expected_bytes = 2 * sizeof(Zone);

  // First use builds and publishes. A fresh RefAccess maps the same file.
  auto first = query_file(source);
  assert(first.matches == expected && first.built == expected_bytes && first.mapped == 0);
  auto reopened = query_file(source);
  assert(reopened.matches == expected && reopened.built == 0 &&
         reopened.mapped == expected_bytes);

  // A corrupted payload is rejected by checksum before use, rebuilt, and
  // atomically replaced; answers stay exact.
  fs::path zone_file;
  for (const auto &entry : fs::directory_iterator(workspace))
    if (entry.path().extension() == ".zone")
      zone_file = entry.path();
  assert(!zone_file.empty());
  {
    std::fstream file(zone_file, std::ios::binary | std::ios::in | std::ios::out);
    file.seekg(-1, std::ios::end);
    char byte = 0;
    file.read(&byte, 1);
    byte ^= 1;
    file.seekp(-1, std::ios::end);
    file.write(&byte, 1);
  }
  auto repaired = query_file(source);
  assert(repaired.matches == expected && repaired.built == expected_bytes);
  assert(query_file(source).mapped == expected_bytes);

  // Same path and shape, a different source generation must build a distinct
  // summary and return the changed value's entity.
  values.assign(width, 0);
  values[11] = 10;
  present.assign(width, false);
  present[11] = true;
  write_column(source, values, present);
  auto changed = query_file(source);
  assert(changed.matches == std::vector<uint64_t>{base + 11});
  assert(changed.built == expected_bytes && changed.mapped == 0);

  // All-missing and skewed columns produce empty or narrow intervals without
  // admitting false candidates.
  auto empty_source = root / "empty";
  fs::create_directories(empty_source);
  write_column(empty_source, std::vector<uint32_t>(width),
               std::vector<bool>(width, false));
  auto empty = query_file(empty_source, ":fact/empty");
  assert(empty.matches.empty() && empty.built == expected_bytes);
  auto skew_source = root / "skew";
  fs::create_directories(skew_source);
  write_column(skew_source, std::vector<uint32_t>(width, 7),
               std::vector<bool>(width, true));
  auto skew = query_file(skew_source, ":fact/skew");
  assert(skew.matches.empty() && skew.built == expected_bytes);

  // Sparse columns can contain holes that must not be read as raw values.
  Column sparse(":fact/sparse", 'r', {{base, 10}, {base + 1500, 100}});
  RefAccess sparse_access;
  std::vector<uint64_t> sparse_rows;
  sparse_access.visit(sparse, base, base + 1500, keys,
                      [&](uint64_t id) {
                        if (sparse.has(id) && std::binary_search(
                                keys.begin(), keys.end(), sparse.raw(id)))
                          sparse_rows.push_back(id);
                      });
  assert((sparse_rows == std::vector<uint64_t>{base, base + 1500}));
  assert(sparse_access.built_zone_summary_bytes() == 2 * sizeof(Zone));
  assert(sparse_access.mapped_zone_summary_bytes() == 0);

  // Independent processes may publish the same immutable summary concurrently.
  auto concurrent_source = root / "concurrent";
  auto concurrent_index = root / "concurrent-indexes";
  fs::create_directories(concurrent_source);
  write_column(concurrent_source, ordinary_values(), ordinary_presence());
  ::setenv("DATALEVIN_JOLT_REF_INDEX_DIR", concurrent_index.c_str(), 1);
  std::vector<std::thread> threads;
  std::atomic<bool> good{true};
  for (size_t i = 0; i < 8; ++i)
    threads.emplace_back([&] {
      auto answer = query_file(concurrent_source);
      if (answer.matches != expected)
        good.store(false, std::memory_order_relaxed);
    });
  for (auto &thread : threads)
    thread.join();
  assert(good.load());
  auto concurrent_reopen = query_file(concurrent_source);
  assert(concurrent_reopen.matches == expected &&
         concurrent_reopen.mapped == expected_bytes);

  // Missing LMDB identity disables sidecar use instead of treating a column
  // prefix as a database identity.
  auto raw_values = ordinary_values();
  std::vector<unsigned char> bitmap((width + 7) / 8, 0xff);
  BlobSource borrowed([&](std::string_view field) {
    if (field == "0.v")
      return std::string_view(reinterpret_cast<const char *>(raw_values.data()),
                              raw_values.size() * sizeof(uint32_t));
    return std::string_view(reinterpret_cast<const char *>(bitmap.data()), bitmap.size());
  }, snapshot_column_identity(false, {}, "column/21/"));
  Column no_identity(borrowed, 0, ":fact/no-identity", 'r', 4, base,
                     base + width - 1, width);
  RefAccess borrowed_access;
  std::vector<uint64_t> borrowed_rows;
  borrowed_access.visit(no_identity, base, base + width - 1, keys,
                        [&](uint64_t id) { borrowed_rows.push_back(id); });
  assert(borrowed_access.built_zone_summary_bytes() == expected_bytes &&
         borrowed_access.mapped_zone_summary_bytes() == 0);

  fs::remove_all(root);
  ::unsetenv("DATALEVIN_JOLT_REF_INDEX_DIR");
}
