# JOB regression check for the compiled-count build

On December 13, 2026, Javelin completed all 113 JOB queries in a median
of **4.087 s**. The [archived Datalevin JVM](../2026-12-07-job-range-scans/README.md)
took **49.081 s**. Javelin had a lower median on 102 queries. Datalevin
had a lower median on the other 11.

The [compiler experiment](../../../stats-ceb/README.md#compiled-count-branches)
targets join counts. JOB computes minima, so this run checks for regressions
elsewhere in the engine. The [December 12 comparison](../2026-12-12-paired/README.md)
measured time and physical footprint together. This run measured time only.

We followed the [standalone procedure](../../README.md) on a 14-core
Apple M4 Pro with 24 GiB of RAM running macOS 27.0.1. The native build used
jank 0.1-alpha at `-O 3`. One warm-up and eight timed passes used a private
copy of the revision 21 snapshot. All 904 timed answers and the warm-up
matched the reference. The [summary](summary.json) records the file hashes
and all eight suite times. The [query medians](per-query.csv) pair
`jank_ms` with Datalevin's `fc56446e_ms` from the earlier session.

To check the saved answers and recompute the summary offline, run this
from the repository root.

```sh
python3 -B benchmarks/JOB-bench/jank/benchmark.py \
  benchmarks/JOB-bench/results/2026-12-13-branches --summarize
```
