#include "query.cpp"
#include <cassert>
#include <fstream>
using namespace bulk;

namespace {
void write_column(const fs::path &dir, const std::vector<uint32_t> &values) {
  std::ofstream raw(dir / "0.v", std::ios::binary | std::ios::trunc);
  raw.write(reinterpret_cast<const char *>(values.data()),
            values.size() * sizeof(uint32_t));
  std::vector<unsigned char> present((values.size() + 7) / 8, 0xff);
  std::ofstream bits(dir / "0.b", std::ios::binary | std::ios::trunc);
  bits.write(reinterpret_cast<const char *>(present.data()), present.size());
}
std::vector<uint64_t> visit(const fs::path &source,
                            const std::vector<uint32_t> &keys) {
  Column column(source, 0, ":test/ref", 'r', 4, 100, 107, 8);
  RefAccess access;
  std::vector<uint64_t> ids;
  access.visit(column, 100, 107, keys, [&](uint64_t id) { ids.push_back(id); });
  ids.erase(std::remove_if(ids.begin(), ids.end(), [&](uint64_t id) {
              return !column.has(id) ||
                  std::find(keys.begin(), keys.end(), column.raw(id)) == keys.end();
            }), ids.end());
  std::sort(ids.begin(), ids.end());
  return ids;
}
} // namespace

int main() {
  auto root = fs::temp_directory_path() /
      ("dtlv-ref-index-" + std::to_string(::getpid()));
  auto source = root / "columns", sidecar = reference_index_directory(source);
  fs::create_directories(source);
  fs::create_directories(sidecar);
  auto values = std::vector<uint32_t>{1, 5, 9, 5, 13, 9, 17, 5};
  write_column(source, values);
  {
    Column column(source, 0, ":test/ref", 'r', 4, 100, 107, 8);
    RefAccess access;
    const auto bytes = RefDirectory::bytes(values.size());
    assert(access.prepare(column) == bytes);
    assert(access.built_bytes() == bytes && access.mapped_bytes() == 0);
  }
  size_t sidecars = 0;
  for (const auto &entry : fs::directory_iterator(sidecar))
    sidecars += entry.path().extension() == ".rdi2";
  assert(sidecars == 1);
  {
    Column column(source, 0, ":test/ref", 'r', 4, 100, 107, 8);
    RefAccess access;
    const auto bytes = RefDirectory::bytes(values.size());
    assert(access.prepare(column) == bytes);
    assert(access.mapped_bytes() == bytes && access.built_bytes() == 0);
  }
  assert((visit(source, {5, 9}) == std::vector<uint64_t>{101, 102, 103, 105, 107}));

  // Corrupt a sidecar payload. The page checksum must reject it before
  // emitting candidates, then preserve results through the scan fallback.
  for (const auto &entry : fs::directory_iterator(sidecar))
    if (entry.path().extension() == ".rdi2") {
      std::fstream file(entry.path(), std::ios::binary | std::ios::in | std::ios::out);
      const auto offset = sizeof(RefDirectory::Header) +
          (RefDirectory::buckets + 1) * sizeof(uint32_t);
      file.seekg(static_cast<std::streamoff>(offset));
      char byte = 0;
      file.read(&byte, 1);
      byte ^= 1;
      file.seekp(static_cast<std::streamoff>(offset));
      file.write(&byte, 1);
    }
  assert((visit(source, {5, 9}) == std::vector<uint64_t>{101, 102, 103, 105, 107}));

  // Reopen a multi-tile sidecar with independent checksums for selected rows.
  const auto large = root / "large";
  const auto paged = reference_index_directory(large);
  fs::create_directories(large);
  const auto width = 2 * RefDirectory::tile_rows + 193;
  std::vector<uint32_t> rows(width);
  for (size_t i = 0; i < rows.size(); ++i)
    rows[i] = i % 2 ? 1 : 128;
  for (auto i : {size_t(17), size_t(RefDirectory::tile_rows) + 77, rows.size() - 8})
    rows[i] = 127;
  write_column(large, rows);
  Column column(large, 0, ":large/ref", 'r', 4, 1, width, width);
  RefDirectory initial(column, paged);
  RefDirectory clean(column, paged);
  assert(clean.mapped_file() && clean.page_format);
  auto collect = [&](const RefDirectory &directory, const std::vector<uint32_t> &keys) {
    std::vector<uint64_t> found;
    directory.visit(column, 1, width, keys, [&](uint64_t id) { found.push_back(id); });
    std::sort(found.begin(), found.end());
    return found;
  };
  const auto sparse = std::vector<uint64_t>{18, RefDirectory::tile_rows + 78, width - 7};
  std::vector<uint32_t> all{1, 127, 128};
  std::vector<uint64_t> dense(width);
  std::iota(dense.begin(), dense.end(), 1);
  // Independent readers race to validate shared pages and then revisit them.
  std::vector<uint64_t> other;
  std::thread reader([&] { other = collect(clean, all); });
  assert(collect(clean, {127}) == sparse);
  reader.join();
  assert(other == dense && collect(clean, all) == dense);

  auto read_header = [](std::fstream &file) {
    RefDirectory::Header header{};
    file.read(reinterpret_cast<char *>(&header), sizeof(header));
    assert(file);
    return header;
  };
  // Construct a genuine legacy file from the same packed payload.
  const auto old_dir = root / "legacy";
  fs::create_directories(old_dir);
  auto old_file = old_dir / initial.index_path.filename();
  old_file.replace_extension(".rdi");
  {
    std::fstream file(initial.index_path, std::ios::binary | std::ios::in);
    auto header = read_header(file);
    std::vector<char> payload(header.checksums_offset - sizeof(header));
    file.read(payload.data(), payload.size());
    assert(file);
    header.magic[6] = '1';
    header.version = 1;
    std::ofstream legacy(old_file, std::ios::binary);
    legacy.write(reinterpret_cast<const char *>(&header), sizeof(header));
    legacy.write(payload.data(), payload.size());
    for (size_t t = 0; t < 3; ++t) {
      const auto *counts = initial.read_offsets + t * (RefDirectory::buckets + 1);
      const auto check = RefDirectory::checksum(counts, RefDirectory::buckets + 1,
          initial.read_rows + counts[0], counts[RefDirectory::buckets] - counts[0]);
      legacy.write(reinterpret_cast<const char *>(&check), sizeof(check));
    }
    assert(legacy);
  }
  RefDirectory legacy(column, old_dir);
  assert(legacy.mapped_file() && !legacy.page_format);
  assert(collect(legacy, {127}) == sparse);
  assert(collect(legacy, all) == dense);
  assert(std::distance(fs::directory_iterator(old_dir), fs::directory_iterator{}) == 1);

  // Damage the selected posting page in the final, short tile. Earlier
  // tiles must not emit anything before the whole access is preflighted.
  {
    std::fstream file(initial.index_path, std::ios::binary | std::ios::in | std::ios::out);
    const auto header = read_header(file);
    const auto posting = initial.read_offsets[2 * (RefDirectory::buckets + 1) + 127];
    file.seekp(header.rows_offset + posting * sizeof(uint16_t));
    const uint16_t damaged = 65535;
    file.write(reinterpret_cast<const char *>(&damaged), sizeof(damaged));
    assert(file);
  }
  RefDirectory damaged(column, paged);
  size_t emitted = 0;
  for (int iteration = 0; iteration < 2; ++iteration) {
    try {
      damaged.visit(column, 1, width, {127}, [&](uint64_t) { ++emitted; });
      assert(false);
    } catch (const RefDirectory::Corrupt &) {
      assert(emitted == 0);
    }
  }
  RefAccess fallback;
  std::vector<uint64_t> recovered;
  fallback.visit(column, 1, width, {127}, [&](uint64_t id) {
    if (column.raw(id) == 127)
      recovered.push_back(id);
  });
  assert(recovered == sparse);

  // Same path and dimensions, different contents: file identity invalidates
  // the old sidecar and the reopened reader returns only new matches.
  values = {2, 2, 5, 2, 2, 2, 2, 2};
  write_column(source, values);
  assert((visit(source, {5, 9}) == std::vector<uint64_t>{102}));
  // A read-only or unavailable cache still leaves the immutable column queryable.
  const auto blocked = root / "blocked";
  fs::create_directories(blocked);
  write_column(blocked, values);
  std::ofstream(reference_index_directory(blocked)) << "occupied";
  assert((visit(blocked, {5, 9}) == std::vector<uint64_t>{102}));
  assert(reference_index_directory(root / "file.db", true) == root / "file.db.jolt-ref-index");
  fs::remove_all(root);

  // The production helper must not turn a group prefix into an identity when
  // the underlying LMDB environment could not be fingerprinted.
  const auto missing = snapshot_column_identity(false, {}, "column/21/");
  assert(missing.empty());
  const auto stable = snapshot_column_identity(true, "db|txn=7", "column/21/");
  assert(stable == "db|txn=7|column/21/");

  auto borrowed_root = fs::temp_directory_path() /
      ("dtlv-borrowed-ref-" + std::to_string(::getpid()));
  auto borrowed_index = borrowed_root / "indexes";
  fs::create_directories(borrowed_root);
  auto borrowed_values = [&](std::vector<uint32_t> &data) {
    std::vector<char> bits(1, static_cast<char>(0xff));
    BlobSource borrowed(
        [&](std::string_view name) {
          if (name == "0.v")
            return std::string_view(reinterpret_cast<const char *>(data.data()),
                                    data.size() * sizeof(uint32_t));
          return std::string_view(bits.data(), bits.size());
        },
        missing, borrowed_index);
    Column column(borrowed, 0, ":same/ref", 'r', 4, 200, 207, 8);
    RefAccess access;
    const auto bytes = RefDirectory::bytes(8);
    assert(access.prepare(column) == bytes);
    assert(access.built_bytes() == bytes && access.mapped_bytes() == 0);
    std::vector<uint64_t> matches;
    access.visit(column, 200, 207, {5},
                 [&](uint64_t id) { matches.push_back(id); });
    return matches;
  };
  std::vector<uint32_t> first_values{5, 1, 1, 1, 1, 1, 1, 1};
  std::vector<uint32_t> second_values{1, 1, 5, 1, 1, 1, 1, 1};
  assert((borrowed_values(first_values) == std::vector<uint64_t>{200}));
  assert((borrowed_values(second_values) == std::vector<uint64_t>{202}));
  assert(!fs::exists(borrowed_index));
  fs::remove_all(borrowed_root);
}
