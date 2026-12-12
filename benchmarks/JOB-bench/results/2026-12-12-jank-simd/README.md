# Javelin SIMD results on IMDb JOB

Javelin ran 113 queries in **4.090 s**, down from **5.087 s** in the same
experiment. The combined build finished first in all eight rounds. Every
query's median improved, with reductions ranging from 6.8% to 35.7%. All
2,712 timed answers matched the archived results.

![Suite times for the three jank builds and time saved on each query](simd-rounds.svg)

| jank build | Median suite time | Range | Median instructions | Median peak footprint |
| --- | ---: | ---: | ---: | ---: |
| Baseline | 5.087 s | 4.945–5.138 s | 87.03 billion | 202.2 MiB |
| SIMD presence filter | 4.657 s | 4.600–4.760 s | 78.38 billion | 202.4 MiB |
| Filter and reference checks | **4.090 s** | 4.056–4.170 s | 67.31 billion | 202.2 MiB |

[All runs](runs.json) · [Per-query medians](comparison.csv) ·
[Build hashes and statistics](simd.json) · [Raw results and scripts](captures.tar.gz)

## What changed

The [column executor](../../../../src/javelin/query/masks.jank) tracks
candidate entities with one byte per row. A column uses a packed bitmap
to record which entities have a value.

1. **Presence filtering.** The first change tests 16 candidates against two
   bytes of presence bits in parallel. It handles a misaligned prefix and
   a partial final block one row at a time. Empty blocks can skip ahead.
   This cut median suite time by 8.5%.
2. **Reference joins.** For dense candidate sets with 32-bit references,
   the second change computes four target offsets and checks their bounds
   together. The four target bytes are still read individually. Short,
   sparse or wide inputs use the scalar loop. This saved another 12.2%
   relative to the presence-only build.

The two changes together reduced time by **19.6%** and retired instructions
by **22.7%**. The reference change helped 109 of 113 per-query medians over
the presence-only build. Queries 1b, 5b, 10a and 10b were slightly slower,
with the largest increase under 0.7 ms. All four remained faster than the
baseline.

The jank loops use a small Clang vector adapter. The M4 Pro build emitted
16-byte mask operations and four-lane integer comparisons. The
[regression tests](../../../../test/jank/mask_simd.jank) cover missing
values, sparse masks, unaligned loads, short tails, out-of-range keys and
the 32-bit boundary. Timings here apply to Apple silicon.

## Five-engine comparison

![Query latency by family for jank, Jolt, JVM Datalevin, PostgreSQL and SQLite](job-family-latency.svg)

[All 113 queries](job-query-latency.svg) · [Timings](per-query.csv) ·
[Suite totals](summary.json) · [Memory](memory.json) · [Samples](memory-samples.csv)

Only jank was rerun. The four [archived comparisons](../2026-12-07-job-range-scans/README.md)
used the same 14-core Apple M4 Pro with 24 GiB of RAM on December 6–7, 2026.
The new build took 35.5% less time than Jolt `b4480dfc` and beat it on 85
queries. JVM Datalevin took 12.0 times as long. SQLite's total includes nine
60-second timeouts and nine completed queries with different answers under
its default `LIKE` semantics.

## Measurement and verification

The baseline executable matches the SHA-256 of the [previous jank run](../2026-12-12-jank/memory.json).
That run measured 5.035 s. The 5.087 s baseline here comes from rerunning it
alongside the two candidates. All three used jank AOT `-O 3`, the same 113
forms in the same order, and the same read-only DLMDB snapshot at revision
21 with 277,878,454 facts. The snapshot hash matched before and after.

Each build had one verified warm-up, followed by eight fresh processes per
build. Runs were serial. Every round ran all three builds and the next
round reversed that order. All six permutations occurred. The
[benchmark](../../jank/job_bench.jank) times each `d/q` call through
collecting its rows. Startup, opening the store and checking answers fall
outside the query timers. Suite times use the median of complete passes.
Chart bars sum the per-query medians, which total 4.081 s for jank.

The table above uses whole-process counters from macOS `/usr/bin/time -l`.
For comparison with earlier engines, the original sampler separately
measured the combined build every 100 ms over eight more runs. The median
sampled peak was **201.9 MiB** of physical footprint and **2.481 GiB** of
resident memory. All 904 answers matched in those runs.

### Recheck the results offline

From the repository root, these commands verify the 24 timed passes against
the original reference data and regenerate the three-build comparison.

```sh
out=benchmarks/JOB-bench/results/2026-12-12-jank-simd
work=$(mktemp -d)
tar -xzf "$out/captures.tar.gz" -C "$work"
python3 "$work/simd.py" "$work" --summarize
cmp "$work/summary.json" "$out/simd.json"
cmp "$work/comparison.csv" "$out/comparison.csv"
```

To reproduce the timed runs on macOS, start with the
[jank build instructions](../../../../examples/jank/README.md) and a copy
of the [IMDb database](../../README.md#imdb-snapshot).
Set `JOB_STORE` to the directory containing `data.mdb`. The following
commands build isolated copies of the sources from the baseline commit,
substituting the two measured mask implementations from the archive.
The `src/datajolt` path below belongs to the baseline commit.

```sh
script/build-jank-dlmdb
export DLMDB_INCLUDE_DIR="$PWD/target/jank/dlmdb/libraries/liblmdb"
export DATALEVIN_DLMDB_LIBRARY="$PWD/target/jank/libdlmdb.dylib"
for build in baseline presence combined
do
  dir="$work/$build/src-tree"
  mkdir -p "$dir"
  git archive 6db6e65a src script/build-jank-job benchmarks/JOB-bench/jank | tar -xf - -C "$dir"
  if [ "$build" != baseline ]; then
    cp "$work/$build/masks.jank" "$dir/src/datajolt/query/masks.jank"
  fi
  (cd "$dir" && script/build-jank-job)
  cp "$dir/target/jank/job/job-bench" "$work/$build/job-bench"
done
python3 "$work/simd.py" "$work/rerun" --store "$JOB_STORE" \
  --baseline "$work/baseline/job-bench" --presence "$work/presence/job-bench" \
  --combined "$work/combined/job-bench"
```
