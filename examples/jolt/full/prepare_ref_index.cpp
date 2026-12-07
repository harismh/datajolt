// Prepare reusable reference directories for one immutable columns snapshot.
#include "query.cpp"
#include <iostream>

int main(int argc, char **argv) {
  try {
    require(argc == 3, "Usage: prepare-ref-index COLUMNS-DIRECTORY INDEX-DIRECTORY");
    require(::setenv("DATALEVIN_JOLT_REF_INDEX_DIR", argv[2], 1) == 0,
            "Cannot configure reference index directory");
    Store store(argv[1]);
    size_t indexed = 0, bytes = 0;
    for (const auto &[name, column] : store.columns)
      if (column->type == 'r') {
        auto added = store.references.prepare(*column);
        if (added) {
          ++indexed;
          bytes += added;
        }
      }
    uint64_t disk_bytes = 0;
    for (const auto &entry : fs::directory_iterator(argv[2])) {
      const auto extension = entry.path().extension();
      if (entry.is_regular_file() && (extension == ".rdi" || extension == ".rdi2"))
        disk_bytes += entry.file_size();
    }
    std::cout << "prepared " << indexed << " directories; resident budget "
              << bytes << " bytes; mapped index files " << disk_bytes << " bytes\n";
    return 0;
  } catch (const std::exception &e) {
    std::cerr << e.what() << '\n';
    return 1;
  }
}
