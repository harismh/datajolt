#include "ref_access.hpp"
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
  auto source = root / "columns", sidecar = root / "indexes";
  fs::create_directories(source);
  fs::create_directories(sidecar);
  auto values = std::vector<uint32_t>{1, 5, 9, 5, 13, 9, 17, 5};
  write_column(source, values);
  ::setenv("DATALEVIN_JOLT_REF_INDEX_DIR", sidecar.c_str(), 1);
  {
    Column column(source, 0, ":test/ref", 'r', 4, 100, 107, 8);
    RefAccess access;
    const auto bytes = RefDirectory::bytes(values.size());
    assert(access.prepare(column) == bytes);
    assert(access.built_bytes() == bytes && access.mapped_bytes() == 0);
  }
  size_t sidecars = 0;
  for (const auto &entry : fs::directory_iterator(sidecar))
    sidecars += entry.path().extension() == ".rdi";
  assert(sidecars == 1);
  {
    Column column(source, 0, ":test/ref", 'r', 4, 100, 107, 8);
    RefAccess access;
    const auto bytes = RefDirectory::bytes(values.size());
    assert(access.prepare(column) == bytes);
    assert(access.mapped_bytes() == bytes && access.built_bytes() == 0);
  }
  assert((visit(source, {5, 9}) == std::vector<uint64_t>{101, 102, 103, 105, 107}));

  // Corrupt a sidecar payload. The per-tile checksum must reject it before
  // emitting candidates, then preserve results through the scan fallback.
  for (const auto &entry : fs::directory_iterator(sidecar))
    if (entry.path().extension() == ".rdi") {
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

  // Same path and dimensions, different contents: file identity invalidates
  // the old sidecar and the reopened reader returns only new matches.
  values = {2, 2, 5, 2, 2, 2, 2, 2};
  write_column(source, values);
  assert((visit(source, {5, 9}) == std::vector<uint64_t>{102}));
  fs::remove_all(root);
  ::unsetenv("DATALEVIN_JOLT_REF_INDEX_DIR");
}
