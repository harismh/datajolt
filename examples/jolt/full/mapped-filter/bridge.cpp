#include "../columns.hpp"

#include <algorithm>
#include <array>
#include <chrono>
#include <iostream>
#include <memory>
#include <numeric>

namespace {
using namespace bulk;

constexpr int64_t max_billing = 5;
constexpr uint64_t max_slice = 65536;

std::unique_ptr<Column> find_column(const fs::path &root,
                                    const std::string &target, char expected) {
  std::ifstream catalog(root / "catalog.tsv");
  std::string version, name;
  uint64_t facts, lo, hi, count;
  char type;
  require(bool(catalog >> version >> facts) && version == "DTLV-JOLT-BULK-LE64-V1",
          "Invalid bulk catalog");
  for (int i = 0; catalog >> name >> type >> lo >> hi >> count; ++i) {
    if (name == target) {
      require(type == expected && count, "Missing or ill-typed " + target);
      return std::make_unique<Column>(root, i, name, type, lo, hi, count);
    }
  }
  throw std::runtime_error("Missing " + target);
}

std::string_view role_name(const Mapping &strings, uint64_t offset) {
  require(offset <= strings.size && strings.size - offset >= 4,
          "Invalid role string offset");
  auto length = be32(strings.data + offset);
  require(length <= strings.size - offset - 4, "Short role string");
  return {strings.data + offset + 4, length};
}

bool in_domain(const std::vector<uint64_t> &words, uint64_t ref) {
  return ref / 64 < words.size() &&
         (words[ref / 64] & (uint64_t(1) << (ref % 64)));
}

struct Slice {
  std::unique_ptr<Column> billing, roles;
  uint64_t start;
  std::vector<uint64_t> ids, words, result;
  std::array<uint64_t, 7> metadata;

  Slice(const fs::path &root, uint64_t offset, uint64_t count)
      : billing(find_column(root, ":cast-info/nr-order", 'l')),
        roles(find_column(root, ":cast-info/role", 'r')) {
    const uint16_t endian = 1;
    require(*reinterpret_cast<const unsigned char *>(&endian) == 1,
            "Fixture requires the little-endian bulk layout");
    auto lo = std::max(billing->lo, roles->lo);
    auto hi = std::min(billing->hi, roles->hi);
    require(lo <= hi && offset <= hi - lo && count && count <= max_slice &&
                count - 1 <= hi - lo - offset,
            "Slice is outside the common column ranges or exceeds 65536 rows");
    start = lo + offset;
    ids.resize(count);
    std::iota(ids.begin(), ids.end(), start);
    result.resize(count);

    auto kinds = find_column(root, ":role-type/role", 's');
    Mapping strings(root / "strings.bin");
    require(kinds->hi <= 1024, "Unexpected IMDb role domain");
    words.resize(kinds->hi / 64 + 1);
    size_t selected = 0;
    for (auto id = kinds->lo; id <= kinds->hi; ++id) {
      if (!kinds->has(id))
        continue;
      auto role = role_name(strings, kinds->raw(id));
      if (role == "actor") {
        words[id / 64] |= uint64_t(1) << (id % 64);
        ++selected;
      }
    }
    require(selected == 1, "Expected one IMDb actor role");
    auto billing_bit = (start - billing->lo) % 8;
    auto role_bit = (start - roles->lo) % 8;
    metadata = {start, count, billing_bit, role_bit,
                (billing_bit + count + 7) / 8, (role_bit + count + 7) / 8,
                words.size()};
  }

  [[gnu::noinline]] size_t filter(size_t count) {
    require(count <= ids.size(), "Candidate count exceeds slice");
    size_t n = 0;
    for (size_t i = 0; i < count; ++i) {
      auto id = ids[i];
      if (billing->has(id) && roles->has(id) &&
          in_domain(words, roles->raw(id)) &&
          static_cast<int64_t>(billing->raw(id)) <= max_billing)
        result[n++] = id;
    }
    return n;
  }

  void describe() {
    size_t billing_probes = 0, role_probes = 0, role_reads = 0, word_reads = 0;
    size_t billing_reads = 0;
    for (auto id : ids) {
      ++billing_probes;
      if (!billing->has(id))
        continue;
      ++role_probes;
      if (!roles->has(id))
        continue;
      ++role_reads;
      auto role = roles->raw(id);
      if (role / 64 < words.size())
        ++word_reads;
      if (in_domain(words, role))
        ++billing_reads;
    }
    auto kept = filter(ids.size());
    std::cout << "start=" << start << " candidates=" << ids.size()
              << " presence_probes=" << billing_probes << "+" << role_probes
              << " role_reads=" << role_reads << " word_reads=" << word_reads
              << " billing_reads=" << billing_reads << " selected=" << kept
              << " checksum=" << std::accumulate(result.begin(), result.begin() + kept, uint64_t(0))
              << "\n";
  }
};

thread_local std::string last_error;
} // namespace

extern "C" void *mf_open(const char *path, uint64_t offset, uint64_t count) {
  try {
    return new Slice(path, offset, count);
  } catch (const std::exception &e) {
    last_error = e.what();
    return nullptr;
  }
}
extern "C" const char *mf_error() { return last_error.c_str(); }
extern "C" void mf_close(void *ptr) { delete static_cast<Slice *>(ptr); }

extern "C" int64_t mf_filter(void *ptr, uint64_t count) {
  try {
    return static_cast<Slice *>(ptr)->filter(count);
  } catch (const std::exception &e) {
    last_error = e.what();
    return -1;
  }
}

// Pointers borrow the live Slice. Only buffer 7 is an output.
extern "C" const void *mf_buffer(void *ptr, int slot) {
  const auto &s = *static_cast<Slice *>(ptr);
  switch (slot) {
  case 0: return s.metadata.data();
  case 1: return s.ids.data();
  case 2: return s.billing->values.data + 8 * (s.start - s.billing->lo);
  case 3: return s.roles->values.data + 8 * (s.start - s.roles->lo);
  case 4: return s.billing->present.data + (s.start - s.billing->lo) / 8;
  case 5: return s.roles->present.data + (s.start - s.roles->lo) / 8;
  case 6: return s.words.data();
  case 7: return s.result.data();
  default: return nullptr;
  }
}

#ifdef MAPPED_FILTER_EXECUTABLE
int main(int argc, char **argv) {
  try {
    require(argc == 4, "Usage: direct BULK_DIRECTORY OFFSET COUNT");
    Slice s(argv[1], std::stoull(argv[2]), std::stoull(argv[3]));
    s.describe();
    constexpr int passes = 8;
    for (int sample = 0; sample < 6; ++sample) {
      uint64_t matches = 0;
      auto then = std::chrono::steady_clock::now();
      for (int pass = 0; pass < passes; ++pass)
        matches += s.filter(s.ids.size());
      auto elapsed = std::chrono::steady_clock::now() - then;
      // Read the native output to keep all writes observable, outside the timer.
      auto checksum = std::accumulate(s.result.begin(), s.result.begin() + matches / passes, uint64_t(0));
      std::cout << (sample ? "direct" : "warmup") << " "
                << std::chrono::duration<double, std::milli>(elapsed).count()
                << " ms, matches=" << matches << " checksum=" << checksum << "\n";
    }
    return 0;
  } catch (const std::exception &e) {
    std::cerr << e.what() << "\n";
    return 1;
  }
}
#endif
