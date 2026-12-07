// Bounded candidate spill batching and compaction checks.
#define DATALEVIN_JOLT_SPILL_TESTS
#include "candidate_rows.hpp"
#include <cassert>
#include <filesystem>

namespace {
using bulk::CandidateRows;
namespace fs = std::filesystem;

void narrow_batch_random_read_and_compact(const fs::path &scratch) {
  CandidateRows rows;
  rows.set_extent(1000, 100999, 128);
  for (uint64_t id = 1000; id < 2000; ++id)
    rows.add(id);
  assert(rows.spilled());
  assert(rows.size() == 1000);
  assert(rows.at(777) == 1777); // flush pending before a random seek
  rows.add(2000);              // append after read/seek
  assert(rows.size() == 1001);

  std::vector<uint64_t> actual;
  rows.each([&](uint64_t id) { actual.push_back(id); });
  assert(actual.size() == 1001 && actual.front() == 1000 && actual.back() == 2000);
  for (size_t i = 0; i < actual.size(); ++i)
    assert(actual[i] == 1000 + i);
  assert(rows.spill_write_calls_for_testing() < 50);

  rows.retain([](uint64_t id) { return id % 100 == 0; });
  assert(!rows.spilled());
  assert(rows.size() == 11);
  for (size_t i = 0; i < rows.size(); ++i)
    assert(rows.at(i) == 1000 + i * 100);

  // A later growth can spill again after compaction returned this group to
  // memory; the previous append buffer must not remain allocated alongside it.
  for (uint64_t id = 3000; id < 3200; ++id)
    rows.add(id);
  assert(rows.spilled() && rows.size() == 211);
  actual.clear();
  rows.each([&](uint64_t id) { actual.push_back(id); });
  assert(actual.size() == 211 && actual[11] == 3000 && actual.back() == 3199);
  rows.retain([](uint64_t id) { return id % 100 == 0; });
  assert(!rows.spilled() && rows.size() == 13);
  assert(fs::is_empty(scratch));
}

void wide_batches_and_tiny_budget(const fs::path &scratch) {
  constexpr uint64_t base = (uint64_t{1} << 33) + 7;
  CandidateRows wide;
  wide.set_extent(base, base + (uint64_t{1} << 32) + 10000, 1024);
  for (uint64_t i = 0; i < 1000; ++i)
    wide.add(base + i);
  assert(wide.spilled() && wide.size() == 1000);
  assert(wide.at(501) == base + 501);
  std::vector<uint64_t> values;
  wide.each([&](uint64_t id) { values.push_back(id); });
  assert(values.size() == 1000);
  for (size_t i = 0; i < values.size(); ++i)
    assert(values[i] == base + i);
  assert(wide.spill_write_calls_for_testing() < 20);

  CandidateRows tiny;
  tiny.set_extent(0, 100, 1);
  for (uint64_t i = 0; i < 64; ++i)
    tiny.add(i);
  assert(tiny.spilled() && tiny.size() == 64);
  assert(tiny.spill_write_calls_for_testing() == 64);
  assert(tiny.at(63) == 63);
  assert(fs::is_empty(scratch));
}
} // namespace

int main() {
  auto scratch = fs::temp_directory_path() /
      ("dtlv-candidate-batch-" + std::to_string(::getpid()));
  fs::create_directories(scratch);
  ::setenv("DATALEVIN_JOLT_SPILL_DIR", scratch.c_str(), 1);
  narrow_batch_random_read_and_compact(scratch);
  wide_batches_and_tiny_budget(scratch);
  assert(fs::is_empty(scratch));
  fs::remove_all(scratch);
  ::unsetenv("DATALEVIN_JOLT_SPILL_DIR");
}
