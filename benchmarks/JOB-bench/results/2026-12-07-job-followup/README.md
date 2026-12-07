# IMDb JOB after join-order, string-predicate and reference-scan changes

Jolt Datalevin completed all 113 original IMDb queries in **7.94 s** at `84fa1e5d`. The previous executor at `f803c0fa` took **8.90 s** and original JVM Datalevin `fc56446e` took **49.08 s** on the same machine. That is **10.7% less time** than the preceding Jolt commit and a **6.18×** time ratio against the JVM. All Datalevin relations matched, including the five empty answers. [Per-query timings](per-query.csv) · [Summary and individual runs](summary.json)

![IMDb JOB latency by query family for Jolt, JVM Datalevin, PostgreSQL 18.6 and SQLite 3.51.1.](job-family-latency.svg)

[All 113 queries on the same scale](job-query-latency.svg) · [Family chart PNG](job-family-latency.png) · [Per-query chart PNG](job-query-latency.png)

## Four-engine comparison

Jolt and JVM Datalevin were remeasured on December 7. The retained SQL controls come from the archive at commit `39399f68` on the same machine. PostgreSQL 18.6 was measured earlier on December 7 and SQLite 3.51.1 on December 6. Each SQL measurement comes from a fresh client pass after warmup. Datalevin uses median suite times across fresh processes with a warm file cache. [SQL source measurements](../2026-12-06-four-engines/README.md) The chart sums per-query medians for Datalevin, so its family bars can differ slightly from the suite medians here. For each Datalevin build, peak memory is the median of the per-process peaks. Physical footprint is memory charged by macOS. RSS also counts resident file-backed pages.

| Engine | Queries completed | Suite time | Time / Jolt | Peak footprint | Peak RSS |
|---|---:|---:|---:|---:|---:|
| Jolt Datalevin `84fa1e5d` | 113/113 | 7.94 s | 1.00× | 0.433 GiB | 2.812 GiB |
| JVM Datalevin `fc56446e` | 113/113 | 49.08 s | 6.18× | 2.389 GiB | 7.347 GiB |
| PostgreSQL 18.6 (Dec 7 archive) | 113/113 | 172.43 s | 21.71× | 0.976 GiB | 0.978 GiB |
| SQLite 3.51.1 (JDBC, Dec 6 archive) | 104/113 | ≥846.09 s | ≥106.52× | 0.113 GiB | 1.006 GiB |

JVM peak footprint was **5.52×** Jolt’s. JVM peak RSS was **2.61×** Jolt’s. SQLite includes its embedded JDBC host. PostgreSQL includes its server, workers and client. Summed process RSS can count shared mappings more than once.

SQLite timed out on **9** queries at 60 s each. The lower bound counts 60 s for each timeout. Its default ASCII case-insensitive `LIKE` produced **9** completed answers that differed from the original JVM relations. The archived case-sensitive replay matched 9/9 of these queries. On the **95** queries with matching answers on all four engines, the measured totals were **6.34 s Jolt**, **41.29 s JVM**, **152.04 s PostgreSQL** and **219.03 s SQLite**. [Statuses and per-query measurements](per-query.csv)

## What changed

Sol and Luna developed in Jolt v0.8.33 REPLs and tested the public `d/q` path against the upstream JVM rows. All measured engine changes are in the C++ query executor. The Jolt compiler and the physical databases were held constant. [Board evidence](../../../../examples/jolt/board.json) · [Previous compiler attribution](../2026-12-06-four-engines/jolt-jvm-design.md)

| Jolt change | Commit | Suite median | Observed range | Peak footprint |
|---|---|---:|---:|---:|
| Previous Jolt executor | `f803c0fa` | 8.898 s | 8.880–8.960 s | 0.473 GiB |
| Sol · join order | `6c27d10e` | 8.451 s | 8.421–8.606 s | 0.431 GiB |
| Luna · string membership | `d208f58c` | 8.890 s | 8.869–8.936 s | 0.474 GiB |
| Join order + membership | `ebcad582` | 8.301 s | 8.286–8.394 s | 0.430 GiB |
| Join order + reference scans | `8f318357` | 8.142 s | 8.114–8.226 s | 0.432 GiB |
| All three changes | `84fa1e5d` | 7.943 s | 7.907–8.044 s | 0.433 GiB |

![Elapsed times for individual fresh Jolt processes on the measured commits.](job-jolt-changes.svg)

[Component timing chart as a PNG](job-jolt-changes.png)

- **Join order (JOLT-102).** For a large group with leading-wildcard text predicates, the planner samples a neighboring reference column to estimate whether applying an existing join domain first will substantially reduce the text scan. It checks at most 4,096 positions per plan. In the worker trace, `20a` tested 103,853 character names after the change, down from 3,140,339. `6d` tested 285,237 names, down from 4,167,491. [Planner regression](../../../../examples/jolt/full/test_job_plan.cpp)
- **String membership (JOLT-103).** All-string lists with at least four alternatives are sorted once by UTF-8 bytes and probed by binary search and exact equality. An AND/OR tree of LIKE predicates on the same variable now reads its string once per row and preserves short-circuit evaluation. Mixed lists and other expressions use the existing general path. The private search order leaves public UTF-16 minimum ordering intact. [Predicate checks](../../../../examples/jolt/full/test_job_predicates.cpp)
- **Reference scans (JOLT-105).** When an exact posting list is unavailable, a zone or hash bucket can return many candidate rows. The new scan checks a packed reference’s presence and membership before evaluating the remaining predicates. In `31c`, the unmodified registry order exhausted the remaining budget for building exact postings. Both versions visited 35,785,542 rows and retained 241. Generic residual checks fell from 35,785,542 to 24,930. One- to four-key domains keep the existing path. [Reference regression](../../../../examples/jolt/full/test_job_sparse_ref.cpp) · [Worker traces and REPL captures](captures.tar.gz)

The join-order change alone took **5.0% less time** than `f803c0fa`. The string change alone took **0.1% less time**. Adding the reference scan to the join-order and predicate changes took **4.3% less time**. Adding string membership to the join-order and reference-scan build took **2.5% less time**. The table shows the full ranges for interpreting small differences.

### Where the remaining native time went

On a separately instrumented pass at `84fa1e5d`, first scans consumed **5.63 s**, publishing join-key domains **0.63 s**, and subsequent candidate filtering **0.43 s**. Finding aggregate results after reduction took **0.058 s**. These are native phase measurements from one warm pass. The public fresh-process timings above come from the production binary.

The first movie-info scan in `19a` and `19c` still took about 104 ms each, producing 451,039 candidates each time. A bounded per-column bitmap for frequently reused reference values could reduce those scans. Building outgoing domains while qualifying rows could reduce a second traversal. Both are hypotheses suggested by the phase traces. [Per-group counts and phase clocks](captures.tar.gz)

## Which queries changed

`84fa1e5d` was faster on **83/113** per-query medians against `f803c0fa` and **101/113** against the JVM. Savings across individual query medians totaled **1.043 s**. Increases totaled **0.088 s**, with **1** increases above 5 ms. These figures use individual medians, while headline speed ratios use full-suite medians.

| Query | Jolt `f803c0fa` | Jolt `84fa1e5d` | Change | JVM `fc56446e` |
|---|---:|---:|---:|---:|
| 20a | 371.6 ms | 71.9 ms | -299.7 ms | 2079.3 ms |
| 6d | 221.4 ms | 84.2 ms | -137.2 ms | 1304.3 ms |
| 30c | 230.1 ms | 136.5 ms | -93.6 ms | 404.9 ms |
| 31c | 238.1 ms | 145.9 ms | -92.2 ms | 99.0 ms |
| 31a | 234.7 ms | 143.2 ms | -91.4 ms | 324.1 ms |
| 17f | 164.2 ms | 111.5 ms | -52.7 ms | 515.3 ms |
| 7a | 156.0 ms | 232.1 ms | +76.0 ms | 585.6 ms |
| 12a | 87.6 ms | 89.0 ms | +1.4 ms | 594.1 ms |
| 8b | 105.2 ms | 106.6 ms | +1.4 ms | 19.1 ms |

### Why the first `7a` got slower

In the original query order, `7a` rose from **156.0 ms** at `f803c0fa` to **232.1 ms** at `84fa1e5d`. The new plan for the preceding `6d` uses the movie reference. On the previous build, `6d` had already scanned the person reference and spent **78.3 ms** building 35,395 zone summaries. With the new plan, `7a` became the first query to need them and spent **79.0 ms** on that work. In both builds `7a` also built the same 81,567,640-byte directory in about 134 ms. Both paths visited 125,949 candidate rows and ended with eight qualifying cast rows. The two queries together improved from **377.4 to 316.3 ms** using their fresh-process medians.

After the first use, both indexes remained available in the open database. Across the two retained production passes, `7a` averaged **10.22 ms** at `f803c0fa` and **8.85 ms** at `84fa1e5d`. Three separately instrumented builds verified all 678 returned relations. Their cast-index timings isolate the setup cost. One unrelated lookup took 746 ms in the first instrumented `f803c0fa` run, so the fresh-process comparison above uses the six production measurements. The archive includes the three traces, index owners, sampled row counts and public query timings. [Diagnostic evidence](captures.tar.gz)

## Keeping the database open

After a complete warmup, the same process and read view ran all 113 queries twice. The JVM cleared its plan cache before each query and used seeds 397 and 396 for the two passes.

| Engine and commit | Pass 1 | Pass 2 | Mean |
|---|---:|---:|---:|
| Jolt `f803c0fa` | 7.705 s | 7.691 s | 7.698 s |
| Jolt `84fa1e5d` | 6.842 s | 6.843 s | 6.842 s |
| JVM `fc56446e` | 50.832 s | 48.939 s | 49.886 s |

## Protocol and replay

The May 2013 IMDb corpus contains **74,190,187 SQL rows across 21 tables**. The archived SQL receipts contain all 21 verified row counts. SQL timings, returned rows, timeouts and peak memory were imported from the same historical runs and checked against their original SHA-256 manifest. The Jolt public read transaction verified **277,878,454 datoms at revision 21**, loaded through the original CSV constructors. The original JVM `d/q` harness checked every form against its pinned upstream registry, disabled result caching, and cleared the physical plan cache before each query. The fresh JVM runs used seed 397 and a 6 GiB maximum heap. PostgreSQL used C collation and the original SELECTs. SQLite JDBC 3.51.1.0 used WAL, a 1 GiB mmap setting and a 60 s per-query cutoff. [Upstream forms and SQL](https://github.com/datalevin/datalevin/tree/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/JOB-bench) · [Previous four-engine protocol](../2026-12-06-four-engines/README.md)

All four series were measured on the same 14-core Apple M4 Pro with 24 GiB of RAM and macOS 27.0.1. For Jolt, a 6-round Williams design put every build in every position and balanced immediate predecessors. The JVM ran four fresh-process passes. Each measured pass ran serially, through result collection, in the original query order. Memory was sampled every 100 ms through process shutdown. The new Jolt and JVM runs were serial on a shared workstation. A fresh SQLite warmup and an interrupted repeat have been excluded from all reported figures. During the Datalevin runs an unrelated PostgreSQL workload used a median of **1.03 logical CPU cores** in the 10 s samples. The archive includes these aggregate samples. A separate profile timed the first scan, subsequent filtering, domain publication and aggregation, and checked both passes against the same oracle. [Raw observations, native profiles and replay scripts](captures.tar.gz)

The independent EDN verification checked **5,989 returned relations across 53 full Datalevin passes**. SQL projection checks accounted for omitted constant columns, repeated columns and SQL NULL aggregates on empty results. To recheck the archived data, extract `captures.tar.gz`, enter `replay/`, and run `python3 collect.py /path/to/output`. To redraw the charts, run `python3 plot_job.py /path/to/output` with Matplotlib. For new measurements, start with the replay scripts and fixtures in a fresh directory, copy the archived SQL reference, the sampled host context and any JVM control receipts you intend to reuse, configure the database and runtime paths in `config.example.json`, save it as `config.json`, and build each pinned Jolt commit with `freeze.py REPOSITORY SHA`. Run `python3 matrix.py jolt` to repeat the Jolt comparison. The original JVM captures are reusable. An explicit `python3 matrix.py jvm` runs the JVM control again. The SQL reference is already in the bundle and can be re-imported from its pinned Git commit with `python3 sql_reference.py REPOSITORY`. [Results by query](per-query.csv) · [Four-engine data and checksums](captures.tar.gz)
