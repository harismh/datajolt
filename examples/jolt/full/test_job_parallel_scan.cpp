// The scan guest may read immutable inputs, but the caller publishes rows.
#include "query.cpp"
#include <cassert>
#include <chrono>

void check_packed_masks() {
  for (unsigned prefix = 0; prefix < 16; ++prefix) {
    for (unsigned width = 1; width <= 64; ++width) {
      std::vector<char> bitmap((prefix + width + 7) / 8);
      std::vector<char> storage(1 + width * sizeof(uint32_t));
      char *values = storage.data() + 1;
      uint64_t present = 0, equal = 0;
      for (unsigned i = 0; i < width; ++i) {
        const unsigned row = prefix + i;
        const uint32_t value = (row % 5 == 1) ? UINT32_MAX : 0;
        std::memcpy(values + i * sizeof(value), &value, sizeof(value));
        if (row % 3 != 1) {
          bitmap[row / 8] |= 1u << (row & 7);
          present |= uint64_t(1) << i;
        }
        if (value == UINT32_MAX)
          equal |= uint64_t(1) << i;
      }
      assert(packed_presence(bitmap.data(), prefix, width) == present);
      assert(packed_equal(values, width, UINT32_MAX) == equal);
      assert((packed_equal(values, width, 0) & present) == (~equal & present));
    }
  }
}

int main() {
  check_packed_masks();
  static_assert(candidate_group_bytes == (1u << 20));
  constexpr uint64_t base = 101;
  constexpr uint64_t width = (1u << 20) + 128;
  constexpr uint64_t mid = base + width / 2, end = base + width;
  const auto caller = std::this_thread::get_id();

  Store store;
  Plan plan(store, "I 1 vitem\nV i1\nA min vitem");
  struct ScanCase {
    uint64_t width, stride;
    bool worker, spills;
  };
  // A small input stays serial. A large input can use a worker only while
  // its match mask fits. Dense matches spill even when the mask fits.
  for (auto scan : {ScanCase{32768, 3, false, false}, ScanCase{width, 1, true, true},
                    ScanCase{width, 17, true, false}, ScanCase{(1u << 23) + 128, 97, false, false}}) {
    const auto finish = base + scan.width;
    Group group;
    group.lo = base;
    group.hi = finish - 1;
    group.candidates.set_extent(base, group.hi);
    std::atomic<bool> used_worker{false};
    plan.scan_packed(group, base, finish,
                     [&](uint64_t id) {
                       if (id == base + scan.width / 2 && std::this_thread::get_id() != caller)
                         used_worker = true;
                       return (id - base) % scan.stride == 0;
                     },
                     [&](uint64_t id) {
                       assert(std::this_thread::get_id() == caller);
                       group.candidates.add(id);
                     });
    assert(used_worker == scan.worker);
    assert(group.candidates.spilled() == scan.spills);
    uint64_t expected = base;
    group.candidates.each([&](uint64_t row) {
      assert(row == expected);
      expected += scan.stride;
    });
    assert(expected >= finish && expected - scan.stride < finish);
  }

  {
    // The worker split and final batch both start at unusual row offsets.
    const auto begin = base + 3, finish = end - 4;
    Group group;
    group.lo = begin;
    group.hi = finish - 1;
    group.candidates.set_extent(begin, finish - 1);
    std::vector<char> occupancy(width / 8 + 1);
    std::vector<char> values(width * sizeof(uint32_t));
    auto occupied = [](uint64_t row) { return row % 7 != 3; };
    auto key_at = [](uint64_t row) -> uint32_t { return row % 3; };
    for (uint64_t i = 0; i < width; ++i) {
      const auto key = key_at(i);
      std::memcpy(values.data() + i * sizeof(key), &key, sizeof(key));
      if (occupied(i))
        occupancy[i / 8] |= 1u << (i & 7);
    }
    std::atomic<bool> used_worker{false};
    plan.scan_packed_ranges(group, begin, finish, [&](uint64_t lo, uint64_t hi, auto emit) {
      if (std::this_thread::get_id() != caller)
        used_worker = true;
      while (lo < hi) {
        const auto n = unsigned(std::min(uint64_t(64), hi - lo));
        auto hits = packed_presence(occupancy.data(), lo - base, n) &
                    packed_equal(values.data() + (lo - base) * sizeof(uint32_t), n, 0);
        while (hits) {
          emit(lo + __builtin_ctzll(hits));
          hits &= hits - 1;
        }
        lo += n;
      }
    }, [&](uint64_t id) {
      assert(std::this_thread::get_id() == caller);
      group.candidates.add(id);
    });
    assert(used_worker);
    auto expected = begin;
    auto next = [&] {
      while (expected < finish && (!occupied(expected - base) || key_at(expected - base)))
        ++expected;
    };
    group.candidates.each([&](uint64_t id) {
      next();
      assert(id == expected++);
    });
    next();
    assert(expected == finish);
  }
  {
    // A 250,000-row result fits 1 MiB on its own. Reserving an additional
    // 65,544-byte mask reduces the row allowance and forces a bounded spill.
    Group near_budget;
    near_budget.lo = base;
    near_budget.hi = end - 1;
    near_budget.candidates.set_extent(base, end - 1);
    std::atomic<bool> used_worker{false};
    plan.scan_packed(near_budget, base, end,
                     [&](uint64_t id) {
                       if (std::this_thread::get_id() != caller)
                         used_worker = true;
                       return id < base + 250000;
                     },
                     [&](uint64_t id) { near_budget.candidates.add(id); });
    assert(used_worker);
    assert(near_budget.candidates.spilled());
    assert(near_budget.candidates.size() == 250000);
    uint64_t expected = base;
    near_budget.candidates.each([&](uint64_t row) { assert(row == expected++); });
    assert(expected == base + 250000);
  }

  auto fails = [&](bool caller_fails) {
    Group group;
    group.lo = base;
    group.hi = end - 1;
    group.candidates.set_extent(base, end - 1);
    std::atomic<bool> guest_failed{false};
    try {
      plan.scan_packed(group, base, end,
                       [&](uint64_t id) {
                         if (id == mid) {
                           if (std::this_thread::get_id() != caller)
                             guest_failed = true;
                           throw std::runtime_error("second range");
                         }
                         if (id == mid - 1 && caller_fails) {
                           const auto deadline = std::chrono::steady_clock::now() +
                               std::chrono::seconds(2);
                           while (!guest_failed.load() &&
                                  std::chrono::steady_clock::now() < deadline)
                             std::this_thread::yield();
                           assert(guest_failed);
                           throw std::runtime_error("first range");
                         }
                         return false;
                       },
                       [&](uint64_t) { assert(false); });
      assert(false);
    } catch (const std::runtime_error &e) {
      assert(std::string_view(e.what()) ==
             (caller_fails ? "first range" : "second range"));
    }
    assert(guest_failed);
  };
  fails(false);
  fails(true);
}
