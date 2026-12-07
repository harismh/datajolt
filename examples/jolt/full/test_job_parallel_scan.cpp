// The scan guest may read immutable inputs, but the caller publishes rows.
#include "query.cpp"
#include <cassert>
#include <chrono>

int main() {
  constexpr uint64_t base = 101;
  constexpr uint64_t width = (1u << 20) + 128;
  constexpr uint64_t mid = base + width / 2, end = base + width;
  const auto caller = std::this_thread::get_id();

  for (size_t budget : {size_t(1u << 20), size_t(32u << 20), size_t(64u << 10)}) {
    const auto budget_string = std::to_string(budget);
    ::setenv("DATALEVIN_JOLT_CANDIDATE_BYTES", budget_string.c_str(), 1);
    Store store;
    Plan plan(store, "I 1 vitem\nV i1\nA min vitem");
    Group group;
    group.lo = base;
    group.hi = end - 1;
    group.candidates.set_extent(base, end - 1, budget);
    std::atomic<bool> used_worker{false};
    plan.scan_packed(group, base, end,
                     [&](uint64_t id) {
                       if (id == mid && std::this_thread::get_id() != caller)
                         used_worker = true;
                       return (id - base) % 3 != 1;
                     },
                     [&](uint64_t id) {
                       assert(std::this_thread::get_id() == caller);
                       group.candidates.add(id);
                     });
    assert(used_worker == (budget >= (1u << 20)));
    assert(group.candidates.spilled() == (budget < (32u << 20)));
    uint64_t expected = base;
    group.candidates.each([&](uint64_t row) {
      assert(row == expected);
      ++expected;
      if ((expected - base) % 3 == 1)
        ++expected;
    });
    assert(expected == end);
  }

  ::setenv("DATALEVIN_JOLT_CANDIDATE_BYTES", "1048576", 1);
  Store store;
  Plan plan(store, "I 1 vitem\nV i1\nA min vitem");
  {
    // A 250,000-row result fits 1 MiB on its own. Reserving an additional
    // 65,544-byte mask reduces the row allowance and forces a bounded spill.
    Group near_budget;
    near_budget.lo = base;
    near_budget.hi = end - 1;
    near_budget.candidates.set_extent(base, end - 1, store.candidate_bytes);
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
    group.candidates.set_extent(base, end - 1, store.candidate_bytes);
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
