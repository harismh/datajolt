# Javelin and PostgreSQL on the Join Order Benchmark

On December 12, 2026, Javelin completed all 113 IMDb queries in a median
**3.977 seconds** over eight consecutive passes. PostgreSQL 18.6 took
**109.386 seconds**. Both engines used the same warm-up count, query
order and memory sampler. All **3,616 timed answers** across two
experiments matched the saved results.

## Run order

| Schedule | Engine | Median suite time | Range | Median peak footprint |
| --- | --- | ---: | ---: | ---: |
| Consecutive | Javelin | **3.977 s** | 3.973–3.986 s | 201.0 MiB |
| Consecutive | PostgreSQL | 109.386 s | 96.527–115.482 s | 1,019.0 MiB |
| Alternating | Javelin | **6.830 s** | 3.985–10.007 s | 200.9 MiB |
| Alternating | PostgreSQL | 103.040 s | 97.059–119.518 s | 1,017.0 MiB |

![Eight passes per engine with consecutive and alternating execution](job-run-order.svg)

When we alternated the starting engine, Javelin's median was **4.028 s**
when it followed another Javelin pass and **9.622 s** when it followed
PostgreSQL. The overall median of 6.830 s falls between these groups.
The pattern is consistent with changes in file-cache residency. We did
not measure page faults, so the cause remains open.

We then ran each engine's passes consecutively to match the
[earlier warm-cache experiment](../2026-12-12-jank-simd/README.md).
The five-engine charts use this series. Javelin had a lower median on
106 of 113 queries in the consecutive series and 99 in the alternating
series.

[Five engines by family](job-family-latency.svg) · [All 113 queries](job-query-latency.svg)

| Series | Per pass | Per query | Summary | Raw answers and memory samples |
| --- | --- | --- | --- | --- |
| Consecutive | [Runs](runs.csv) | [Timings](per-query.csv) | [JSON](summary.json) | [Archive](captures.tar.gz) |
| Alternating | [Runs](alternating/runs.csv) | [Timings](alternating/per-query.csv) | [JSON](alternating/summary.json) | [Archive](alternating/captures.tar.gz) |

## Protocol

The [paired runner](../../jank/paired.py) used a 14-core Apple M4 Pro
with 24 GiB of memory on macOS 27.0.1. Each engine ran one warm-up followed
by eight measured passes in each series. Every pass used the same 113
queries in the same order. No two passes overlapped.

1. In the **alternating** series, PostgreSQL warmed up first, then
   Javelin. Javelin ran first in odd rounds and PostgreSQL ran first
   in even rounds.
2. In the **consecutive** series, Javelin warmed up and ran all eight
   passes, then PostgreSQL did the same. This matches the warm-cache
   procedure used for the earlier Javelin measurements.

- **Javelin** ran as a fresh native process for each pass. The
  [runner](../../jank/job_bench.jank) timed each Datalog query from
  `d/q` through result collection. Opening the DLMDB snapshot, checking
  answers and closing the store fell outside the timer.
- **PostgreSQL 18.6** used one private server per series and a fresh
  `psql` connection per pass over a Unix socket. Client timings include
  planning, executing the original SQL and returning the rows.
  The server used C collation, 128 MiB of shared buffers, 4 MiB of work
  memory and up to two parallel workers per gather.
- **Memory** came from the same passes as the timings. The macOS sampler
  recorded physical footprint every 100 ms throughout each client process.
  For PostgreSQL it summed the simultaneous charges for the client, server
  and workers before finding the peak. Clean file-backed pages generally
  fall outside this measure. Longer passes naturally produce more samples.
- **Aggregation** gives each measured pass equal weight. Suite time is the
  median of the eight sums of query times. Memory is the median of the
  eight sampled peaks. The family bars sum per-query medians,
  which can differ from the median suite time.

### Inputs and checks

The [measured Javelin source](https://github.com/harismh/javelin/tree/c371348005e13d03888a62735e39fbc130e0547d/src/javelin)
was compiled ahead of time with jank at `-O 3`. The
[IMDb snapshot](../../README.md#imdb-snapshot) contains 277,878,454 facts
at revision 21. The runner checked the original and prepared snapshot
hashes before and after each series. PostgreSQL loaded the same 21 source
CSVs, verified by SHA-256, into 74,190,187 rows with 44 indexes. A
`VACUUM (ANALYZE)` finished before warm-up. The automatic vacuum and
analyze counters for the user tables stayed constant across every pass.

The [original comparisons](../2026-12-07-job-range-scans/README.md)
supply the Datalog reference results. SQL uses the corresponding
[expected SQL rows](https://github.com/harismh/javelin/tree/489307a867607e582ecf29022e8080dcce9e7209/benchmarks/JOB-bench/results/2026-12-06-four-engines)
with fixed or repeated projections and SQL nulls for empty aggregates.
The runner checks each answer and the query order, including warm-ups.

The five-engine charts retain the December 6–7 results for the Jolt
rewrite, original Datalevin and SQLite. SQLite's time is a lower bound.
Nine queries reached the 60-second limit and nine other answers differed
under SQLite's default `LIKE` semantics.

## Verify the published results

From the repository root, use Python 3.12 or later to check the raw rows,
recompute every peak from its samples and regenerate the tables offline.
Round zero in each `runs.csv` is the warm-up.

```sh
set -eu
results=benchmarks/JOB-bench/results/2026-12-12-paired
work=$(mktemp -d)
for dir in "$results" "$results/alternating"
do
  check="$work/$(basename "$dir")"
  python3 benchmarks/JOB-bench/jank/paired.py "$check" --verify "$dir/captures.tar.gz"
  for file in summary.json runs.csv per-query.csv
  do
    cmp "$check/$file" "$dir/$file"
  done
done
```

## Rerun the comparison

Use a full Git checkout on Apple silicon with the [jank build tools](../../../../examples/jank/README.md)
and PostgreSQL 18.6. Set `JOB_STORE` to the [original DLMDB directory](../../README.md#imdb-snapshot),
`JOB_CSV` to the directory with the 21 extracted CSVs and `JOB_PG_BIN` to
the PostgreSQL 18.6 executable directory. Use absolute paths. The archived
loader checks CSV hashes and creates a private, socket-only cluster.
It leaves the database in the temporary work directory for inspection.

```sh
set -eu
export JOB_REPO="$PWD" JOB_CSV JOB_PG_BIN
work=$(mktemp -d /tmp/javelin-job.XXXXXX)
inputs=benchmarks/JOB-bench/results/2026-12-06-four-engines/captures.tar.gz
git show "489307a867607e582ecf29022e8080dcce9e7209:$inputs" > "$work/setup.tar.gz"
tar -xzf "$work/setup.tar.gz" -C "$work" replay/pg186_common.py replay/package.json \
  replay/load186.py replay/settle186.py
python3 "$work/replay/load186.py"
python3 "$work/replay/settle186.py"
script/build-jank-dlmdb
script/build-jank-job
for schedule in alternating consecutive
do
  python3 benchmarks/JOB-bench/jank/paired.py "$work/$schedule" \
    --schedule "$schedule" --pg-work "$work/replay" \
    --store "$JOB_STORE" --binary target/jank/job/job-bench
done
mv "$work/alternating" "$work/consecutive/alternating"
```

To draw the charts with Matplotlib, run
`python3 benchmarks/JOB-bench/jank/render.py "$work/consecutive"`.
