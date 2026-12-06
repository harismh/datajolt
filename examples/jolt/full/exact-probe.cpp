#include "ref_access.hpp"
#include <sstream>

namespace {
using namespace bulk;
constexpr uint64_t start = 100000, width = 1u << 20;
thread_local std::string result;

struct Observation {
  size_t visited = 0;
  std::vector<uint64_t> matches;
};

Observation observe(RefAccess &access, const Column &col, uint64_t lo,
                    uint64_t hi, const std::vector<uint32_t> &keys) {
  Observation observed;
  auto ordered = keys;
  std::sort(ordered.begin(), ordered.end());
  access.visit(col, lo, hi, keys, [&](uint64_t row) {
    require(row >= lo && row <= hi && row >= col.lo && row <= col.hi,
            "Reference access emitted outside the requested range");
    ++observed.visited;
    if (col.has(row) && std::binary_search(ordered.begin(), ordered.end(), col.raw(row)))
      observed.matches.push_back(row - start);
  });
  return observed;
}

void edn_matches(std::ostream &out, const Observation &observed) {
  out << '[';
  for (auto row : observed.matches)
    out << row << ' ';
  out << ']';
}

#ifndef DTLV_REF_BASELINE
void stats(std::ostream &out, ExactRefStats stats) {
  out << "{:builds " << stats.builds << " :build-rows " << stats.build_rows
      << " :samples " << stats.sample_rows << " :cold " << stats.cold_visits
      << " :retained " << stats.retained_visits << " :emitted " << stats.emitted
      << " :fallbacks " << stats.fallbacks << " :bytes " << stats.bytes << '}';
}
#endif
} // namespace

extern "C" const char *dtlv_exact_ref_probe(const char *path, uint64_t fact_count) {
  try {
    const Column ref(path, 0, ":test/reference", 'r', start, start + width - 1, fact_count);
    std::vector<uint32_t> keys;
    for (uint32_t key = 10032; key >= 10000; --key)
      keys.push_back(key);
    keys.push_back(10001); // A duplicated key must not duplicate a posting.

    RefAccess access;
    auto cold = observe(access, ref, ref.lo, ref.hi, keys);
    auto subset = observe(access, ref, start + 60, start + 1200, keys);
    auto retained = observe(access, ref, ref.lo, ref.hi, keys);
#ifdef DTLV_REF_BASELINE
    auto clipped = observe(access, ref, start, start + 64, keys);
    auto empty = observe(access, ref, start, start - 1, keys);
#else
    auto clipped = observe(access, ref, start - 10, start + 64, keys);
    auto empty = observe(access, ref, 0, start - 1, keys);
#endif

    std::ostringstream out;
    out << "{:cold " << cold.visited << " :retained " << retained.visited
        << " :subset " << subset.visited << " :clipped " << clipped.visited
        << " :empty " << empty.visited << " :cold-matches ";
    edn_matches(out, cold);
    out << " :retained-matches ";
    edn_matches(out, retained);
    out << " :subset-matches ";
    edn_matches(out, subset);
    out << " :clipped-matches ";
    edn_matches(out, clipped);

#ifndef DTLV_REF_BASELINE
    out << " :exact ";
    stats(out, access.stats());
    auto dense = keys;
    dense.push_back(100); // Sampled in every block, so this must scan.
    observe(access, ref, ref.lo, ref.hi, dense);
    out << " :after-dense ";
    stats(out, access.stats());

    ExactRefLimits limited;
    limited.build_rows = width - 1;
    limited.bytes = 0;
    RefAccess budget(limited);
    auto fallback = observe(budget, ref, ref.lo, ref.hi, keys);
    require(fallback.matches == cold.matches, "Budget fallback changed exact matches");
    out << " :budget-scan " << fallback.visited << " :budget ";
    stats(out, budget.stats());

    RefAccess narrow;
    auto narrow_fallback = observe(narrow, ref, start + 60, start + 1200, keys);
    require(narrow_fallback.matches == subset.matches, "Narrow fallback changed exact matches");
    out << " :narrow ";
    stats(out, narrow.stats());
#endif
    out << '}';
    result = out.str();
  } catch (const std::exception &e) {
    result = "!" + std::string(e.what());
  }
  return result.c_str();
}
