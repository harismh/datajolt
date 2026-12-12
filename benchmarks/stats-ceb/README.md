# STATS-CEB

STATS-CEB checks the exact size of a join. Javelin runs 146 Datalog
queries covering 58 join patterns over 1,029,842 rows from eight tables.
The [upstream workload](https://github.com/Nathaniel-Han/End-to-End-CardEst-Benchmark/blob/670cb8d4bf4cbfa32f94fdf17f33973d3fd67d1b/workloads/stats_CEB/stats_CEB.sql)
provides both the SQL and the expected count for each query.

## Results

On December 12, 2026, Javelin matched **all 1,168 timed counts** across
eight passes. The median suite time was **0.565 s**. Individual passes
ranged from 0.561 to 0.579 s.

| Javelin build | Verified per pass | Timeouts per pass | Suite time with an 8 s limit per query |
| --- | ---: | ---: | ---: |
| [Weighted tree counts](results/2026-12-12/weighted/per-query.csv) | 146 / 146 | 0 | 0.565 s |
| [Previous engine at `4cb616d1`](results/2026-12-12/baseline/per-query.csv) | 28 / 146 | 118 | ≥ 1,052.075 s |

Both builds used jank 0.1-alpha with ahead-of-time compilation at `-O 3`
on a 14-core Apple M4 Pro with 24 GiB of RAM running macOS 27.0.1. They
used the same column files, query order and public API. The
[previous engine](results/2026-12-12/baseline/summary.json) ran once
while other builds and tests were in progress. Its capped total is a
lower bound. The [new engine](results/2026-12-12/weighted/summary.json)
ran after those tasks finished, with one verified warm-up and eight
measured passes. The different run conditions and timeouts preclude
a precise speedup estimate.

Taking the median for each query across those eight passes, the slowest
was query 140 at **10.20 ms**. Query 58 produced the largest answer,
**17,849,233,970**, in **5.65 ms**. It combines each qualifying user's
badges, votes and post history with links to their posts. The engine
counts the matches on each branch before multiplying them for that user.

## Run the benchmark

From the repository root, use Python 3.9 or newer and the
[jank toolchain](../../README.md#run-locally).

```sh
script/build-jank-dlmdb
python3 benchmarks/stats-ceb/prepare.py
script/build-jank-benchmark stats-ceb
python3 benchmarks/stats-ceb/benchmark.py target/jank/stats-check
```

[Preparation](prepare.py) downloads the pinned archive and checks all
eight CSVs and the SQL file against [their SHA-256 hashes](sources.json).
It imports 4,945,922 facts and prepares the reference indexes. To reuse
a local tarball, set `STATS_CEB_ARCHIVE` to its path.

The default data directory is `target/jank/stats-ceb`. Reuse it for
subsequent runs. To prepare another copy, set `STATS_OUT` to a fresh
directory and pass that directory to the runner with `--data`. The
generated `workload.json` pairs each SQL statement with its Datalog form,
join pattern and reference count.

The [runner](benchmark.py) writes `per-query.csv` and `summary.json` to a
new output directory. It fails on an incorrect count or an incomplete
pass. Use `--prime --runs 8` for a verified warm-up and eight measured passes.

## What the count means

For query 2, a user with three qualifying comments and two qualifying
badges contributes six rows. This is the translated query.

```clojure
(d/count-query
 '[:find ?row_c ?row_b
   :where [?row_c :comments/Id ?pk_c]
          [?row_b :badges/Id ?pk_b]
          [?row_c :comments/UserId ?join_c_UserId]
          [?row_b :badges/UserId ?join_c_UserId]
          [?row_c :comments/Score ?f_c_Score]
          [(= ?f_c_Score 0)]
          [?row_b :badges/Date ?f_b_Date]
          [(<= ?f_b_Date 1410445986)]]
 db)
;; 10220614
```

The [Datalevin translation](https://github.com/datalevin/datalevin/blob/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/stats-ceb/scripts/prepare.py)
projects one entity per table alias, keeping distinct row combinations
even when several rows have the same join key. Each table has a separate
64-bit entity ID range. SQL nulls become absent facts and timestamps use
UTC seconds.

A shared user ID here only has to match across comments and badges.
Joining the users table would also require a matching `:users/Id` fact.
The [planner](../../src/javelin/query/semijoin.jank) preserves that
distinction. The [count executor](../../src/javelin/query/count_tree.jank)
sums matching child counts by key, multiplies independent branch counts
and adds the root weights. It retries with arbitrary-precision integers
if a signed 64-bit operation overflows. Cyclic joins, projections that
drop an entity and very sparse ID ranges use the general evaluator.

## Measurement

Each pass starts a fresh [native process](stats_bench.jank), opens the
memory-mapped columns once and runs the queries in published order. A
monotonic clock measures each public `d/count-query` call, including planning
and execution. Compilation, loading the query forms, opening the snapshot
and checking answers are outside the timer. Suite time sums the calls.

The default limit is eight seconds per query. After a timeout the runner
stops its child process, reopens the snapshot and resumes at the next query.
A timeout contributes eight seconds to the capped total. Its count and
elapsed time stay blank in the CSV. Use `--allow-timeouts` to record a
partial baseline. Incorrect answers still fail the run.

### Reproduce the previous engine

The first run used Javelin [at `4cb616d1`](https://github.com/harismh/javelin/commit/4cb616d19ea1b49e12e94ce74219681b02ae96a2).
To run that engine on the same data, compile this benchmark against
an export of the earlier sources. These commands leave the checkout
untouched.

```sh
base=$(mktemp -d "$PWD/target/jank/stats-before.XXXXXX")
git archive 4cb616d1 src | tar -xf - -C "$base"
script/build-jank-benchmark stats-ceb "$base/src" "$base"
python3 benchmarks/stats-ceb/benchmark.py "$base/measure" \
  --binary "$base/stats-bench" --allow-timeouts
```
