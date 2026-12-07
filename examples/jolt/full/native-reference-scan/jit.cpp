// Scalar Jolt/MIR entries live for the REPL process. Worker threads call
// machine code directly and read that thread's region status on return.
#include <atomic>
#include <cstdint>

namespace {
using Scan = int64_t (*)(int64_t, int64_t, int64_t);
using Status = int64_t (*)();
struct Entry { Scan scan; Status status; };
std::atomic<const Entry *> active{nullptr};
}

extern "C" int dtlv_region_install(uintptr_t scan, uintptr_t status) {
  if (!scan || !status)
    return -1;
  static const Entry first{reinterpret_cast<Scan>(scan), reinterpret_cast<Status>(status)};
  if (reinterpret_cast<uintptr_t>(first.scan) != scan ||
      reinterpret_cast<uintptr_t>(first.status) != status)
    return -1;
  active.store(&first, std::memory_order_release);
  return 0;
}

extern "C" int64_t dtlv_region_run(int64_t block, int64_t present,
                                   int64_t singleton, int64_t *matches) {
  const auto *entry = active.load(std::memory_order_acquire);
  if (!entry) return -1;
  *matches = entry->scan(block, present, singleton);
  return entry->status();
}
