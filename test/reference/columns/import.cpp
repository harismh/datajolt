// Convert the big-endian canonical single-valued EAV stream to a read-only
// snapshot. Input files may interleave or reorder entities; an unpublished
// staging directory keeps interrupted imports separate from every previously
// completed snapshot.
#include "columns.hpp"
#include <iostream>
#include <memory>
using namespace bulk;

struct Output {
  size_t size;
  char *data = nullptr;
  Output(const fs::path &path, size_t n) : size(n) {
    int fd = ::open(path.c_str(), O_RDWR | O_CREAT | O_EXCL, 0600);
    require(fd >= 0, "Cannot create " + path.string());
    if (ftruncate(fd, n)) {
      ::close(fd);
      throw std::runtime_error("Cannot size column");
    }
    if (n) {
      void *p = mmap(nullptr, n, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
      if (p == MAP_FAILED) {
        ::close(fd);
        throw std::runtime_error("Cannot map column");
      }
      data = static_cast<char *>(p);
    }
    ::close(fd);
  }
  void flush() {
    if (data)
      require(msync(data, size, MS_SYNC) == 0, "Cannot flush column");
  }
  ~Output() {
    if (data)
      munmap(data, size);
  }
};

struct Writer {
  std::string name;
  char type;
  uint64_t lo = UINT64_MAX, hi = 0, count = 0;
  uint64_t maximum = 0;
  uint8_t value_bytes = 8;
  std::unique_ptr<Output> values, bits;
  Writer(std::string n, char t) : name(std::move(n)), type(t) {}
  void observe(uint64_t e, uint64_t value) {
    lo = std::min(lo, e);
    hi = std::max(hi, e);
    maximum = std::max(maximum, value);
    ++count;
  }
  void allocate(const fs::path &path, size_t a, bool force_wide) {
    if (!count)
      lo = hi = 0;
    require(hi >= lo && (!count || hi - lo < UINT64_MAX),
            "Invalid entity domain in " + name);
    uint64_t domain = count ? hi - lo + 1 : 0;
    value_bytes = value_width(type, maximum, force_wide);
    require(domain <= SIZE_MAX / value_bytes && domain <= INT64_MAX / value_bytes,
            "Entity domain too wide in " + name);
    uint64_t bitmap = domain / 8 + (domain % 8 != 0);
    require(bitmap <= SIZE_MAX, "Presence bitmap too wide in " + name);
    values = std::make_unique<Output>(path / (std::to_string(a) + ".v"),
                                      size_t(domain) * value_bytes);
    bits = std::make_unique<Output>(path / (std::to_string(a) + ".b"),
                                    size_t(bitmap));
  }
  void put(uint64_t e, uint64_t value) {
    auto i = e - lo;
    unsigned char &byte = reinterpret_cast<unsigned char *>(bits->data)[i >> 3];
    auto mask = 1u << (i & 7);
    if (byte & mask)
      throw std::runtime_error("Multiple facts in cardinality-one column " +
                               name);
    byte |= mask;
    require(valid_value_width(type, value_bytes), "Invalid value width in " + name);
    if (value_bytes == 4) {
      require(value <= UINT32_MAX, "Value does not fit u32 in " + name);
      const uint32_t narrow = static_cast<uint32_t>(value);
      std::memcpy(values->data + size_t(i) * 4, &narrow, 4);
    } else {
      std::memcpy(values->data + size_t(i) * 8, &value, 8);
    }
  }
};

int main(int argc, char **argv) {
  fs::path staging;
  try {
    require(argc == 4 || (argc == 5 && std::string(argv[4]) == "--force-wide"),
            "Usage: import facts.bin schema.tsv fresh-output [--force-wide]");
    const bool force_wide = argc == 5;
    const uint16_t one = 1;
    require(*reinterpret_cast<const char *>(&one) == 1,
            "Bulk layout requires little-endian host");
    fs::path target = argv[3];
    require(!fs::exists(target), "Output already exists");
    auto candidate = target;
    candidate += ".loading-" + std::to_string(getpid());
    require(fs::create_directory(candidate), "Cannot create staging directory");
    staging = candidate;
    std::ifstream manifest(argv[2]);
    require(bool(manifest), "Cannot open schema");
    std::vector<Writer> cols;
    std::string name;
    char type;
    std::map<std::string, bool> names;
    while (manifest >> name) {
      require(bool(manifest >> type), "Incomplete attribute schema");
      require(names.emplace(name, true).second,
              "Duplicate attribute in schema");
      require(type == 's' || type == 'l' || type == 'r' || type == 'd' || type == 't',
              "Unknown type for " + name);
      cols.emplace_back(name, type);
    }
    require(!cols.empty() && cols.size() <= 256, "Invalid schema");
    Mapping input(argv[1]);
    std::ofstream strings(staging / "strings.bin", std::ios::binary);
    strings.exceptions(std::ios::badbit | std::ios::failbit);
    uint64_t facts = 0;
    for (int pass = 0; pass < 2; pass++) {
      uint64_t offset = 0;
      if (pass)
        for (size_t i = 0; i < cols.size(); i++)
          cols[i].allocate(staging, i, force_wide);
      const char *p = input.data;
      size_t left = input.size;
      facts = 0;
      auto read = [&](size_t n) {
        if (n > left)
          throw std::runtime_error("Truncated fact stream");
        auto out = p;
        p += n;
        left -= n;
        return out;
      };
      while (left) {
        auto e = be64(read(8));
        auto a = static_cast<uint8_t>(*read(1));
        if (!e || e > INT64_MAX || a >= cols.size())
          throw std::runtime_error("Invalid entity/attribute");
        auto &col = cols[a];
        uint64_t value = 0;
        if (col.type == 's') {
          const char *len = read(4);
          auto n = be32(len);
          const char *bytes = read(n);
          value = offset;
          if (pass) {
            strings.write(len, 4);
            strings.write(bytes, n);
          }
          offset = checked_add(offset, checked_add(4, n, "string record size"),
                               "string offsets");
        } else if (col.type == 't') {
          auto tuple = read(16);
          value = offset;
          if (pass)
            strings.write(tuple, 16);
          offset = checked_add(offset, 16, "tuple offsets");
        } else {
          value = be64(read(8));
          if (col.type == 'r' && (!value || value > INT64_MAX))
            throw std::runtime_error("Invalid reference in " + col.name);
        }
        if (pass)
          col.put(e, value);
        else
          col.observe(e, value);
        if (++facts % 50000000 == 0)
          std::cerr << "pass " << pass + 1 << " " << facts << " facts\n";
      }
    }
    strings.close();
    std::ofstream index(staging / "catalog.tsv");
    index.exceptions(std::ios::badbit | std::ios::failbit);
    index << catalog_magic << '\t' << facts << "\n";
    for (auto &c : cols) {
      c.values->flush();
      c.bits->flush();
      index << c.name << '\t' << c.type << '\t' << unsigned(c.value_bytes)
            << '\t' << c.lo << '\t' << c.hi << '\t' << c.count << '\n';
    }
    index.close();
    fs::rename(staging, target);
    staging.clear();
    std::cout << facts << " facts\n";
    return 0;
  } catch (const std::exception &e) {
    std::cerr << e.what() << '\n';
    if (!staging.empty()) {
      std::error_code ec;
      fs::remove_all(staging, ec);
    }
    return 1;
  }
}
