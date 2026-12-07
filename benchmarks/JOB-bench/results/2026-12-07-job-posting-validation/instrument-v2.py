from pathlib import Path
import sys
p=Path(sys.argv[1])/'ref_access.hpp'
s=p.read_text().replace('#include <sstream>', '#include <sstream>\n#include <chrono>')
s=s.replace('namespace bulk {','''namespace bulk {
struct PageProbe {
  uint64_t count[2]{}, bytes[2]{}, ns[2]{}, repeats[2]{};
  void finish() {
    if (count[0] || count[1] || repeats[0] || repeats[1])
      std::fprintf(stderr, "RDI-PAGES %llu %llu %llu %llu %llu %llu %llu %llu\\n",
          (unsigned long long)count[0], (unsigned long long)bytes[0],
          (unsigned long long)ns[0], (unsigned long long)repeats[0],
          (unsigned long long)count[1], (unsigned long long)bytes[1],
          (unsigned long long)ns[1], (unsigned long long)repeats[1]);
    *this={};
  }
};
inline thread_local PageProbe page_probe;''',1)
s=s.replace('void validate_part(size_t position, Verify verify) const {',
'''void validate_part(size_t position, size_t length, uint8_t kind, Verify verify) const {''')
s=s.replace('''    if (state == 1)
      return;''','''    if (state == 1) {
      ++page_probe.repeats[kind];
      return;
    }''',1)
s=s.replace('''        state = verify() ? 1 : 2;''','''        const auto start = std::chrono::steady_clock::now();
        state = verify() ? 1 : 2;
        ++page_probe.count[kind];
        page_probe.bytes[kind] += length;
        page_probe.ns[kind] += std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now() - start).count();''')
s=s.replace('''      validate_part(base + part, [&] {''','''      validate_part(base + part, (buckets_per_check + 1) * sizeof(uint32_t), 0, [&] {''')
s=s.replace('''        validate_part(position, [&] {''','''        validate_part(position, std::min<size_t>(rows_per_check, width - page * rows_per_check) *
            sizeof(uint16_t), 1, [&] {''')
s=s.replace('''      } catch (const RefDirectory::Corrupt &) {
        // An invalid''','''      } catch (const RefDirectory::Corrupt &) {
        std::fprintf(stderr, "RDI-FALLBACK %s\\n", ref.name.c_str());
        // An invalid''')
p.write_text(s)
p=p.with_name('query.cpp')
s=p.read_text().replace('''      result = plan.projection.empty() ? plan.execute() : execute_analytic(plan);''',
'''      result = plan.projection.empty() ? plan.execute() : execute_analytic(plan);
      page_probe.finish();''')
p.write_text(s)
