# IMDb JOB after the reference-scan and join-domain experiments

Jolt Datalevin `deeedae5` completed all **113 queries in 7.014 s**, compared with **7.923 s** for `84fa1e5d` in the same rounds. That is **11.5% less time**. Every answer matched the saved original JVM result. Only Jolt ran in this comparison. [Measured commits and individual runs](summary.json) · [Per-query results](per-query.csv)

The final C++17-compatible commit `b685f6d7` ran in **7.003 s** across 4 further fresh runs (median, 6.998–7.024 s). Its two open-database runs averaged **5.912 s**. The production libraries from `deeedae5` and `b685f6d7` had byte-identical machine instructions and read-only constants. The four-engine charts use the final commit’s own measurements, and the component comparison below uses the balanced rounds. [Native section digests and receipts](captures.tar.gz)

![IMDb JOB latency across 33 query families. Jolt is orange and JVM Datalevin is green.](job-family-latency.svg)

[Family chart as PNG](job-family-latency.png) · [All 113 queries](job-query-latency.svg) · [Per-query chart as PNG](job-query-latency.png)

## Jolt changes

Sol and Luna worked from the preceding full-suite profile at `84fa1e5d`. In its retained pass, the initial group scans used 5.63 s and projecting surviving rows into join-key domains used 0.63 s. The two experiments targeted different parts of the public query path. [Previous measurements and phase clocks](../2026-12-07-job-followup/README.md)

- **Sol, JOLT-107.** When a join restricts a packed reference column to one value, the range or bucket scan now tests the 32-bit value and its presence bit directly. Passing rows can go straight to the remaining predicates. In `19a` and `19c`, both versions visited 3,042,304 movie-info rows and retained 451,039. The new check rejected 5,585 rows before general predicate evaluation and eliminated redundant presence and domain lookups on the other 3,036,719. The patch adds no persistent cache. A separate bitmap prototype needed up to 16 MiB of extra cached data. [Reference implementation and regression](../../../../examples/jolt/full/test_job_frequent_ref.cpp)
- **Luna, JOLT-108.** When a group publishes a bound join variable, every surviving row has already satisfied the incoming domain. Once projection has recovered every incoming key, scanning more rows cannot change the result. The executor now stops there and specializes projection for entity IDs and eligible packed references. A different prototype traversed the rows once for all fields together. Its two exploratory full-suite retained passes took 6.966 and 6.963 s, versus 6.789 and 6.831 s at `84fa1e5d`. The measured commit uses independent projections. [Join-domain regression](../../../../examples/jolt/full/test_job_publication.cpp) · [Query executor](../../../../examples/jolt/full/query.cpp)

The measured changes are in the C++ executor used by Jolt. All builds used Jolt v0.8.33 and Apple Clang 21 with the same production flags. The prior report separately measured the Jolt compiler. [Compiler measurements and port timeline](../2026-12-06-four-engines/jolt-jvm-design.md)

| Engine change | Jolt commit | Fresh median | Fresh range | Open database, two-pass mean | Peak footprint | Peak RSS |
|---|---|---:|---:|---:|---:|---:|
| Previous executor | `84fa1e5d` | 7.923 s | 7.897–7.959 s | 6.889 s | 0.431 GiB | 2.810 GiB |
| Packed singleton references | `602c73e4` | 7.200 s | 7.182–7.243 s | 6.127 s | 0.432 GiB | 2.812 GiB |
| Join-domain publication | `53e8f253` | 7.743 s | 7.704–7.832 s | 6.678 s | 0.434 GiB | 2.813 GiB |
| Both changes | `deeedae5` | 7.014 s | 6.994–7.042 s | 5.913 s | 0.430 GiB | 2.811 GiB |

The prior published suite median at `84fa1e5d` was 7.943 s. The 7.923 s measurement above is the contemporaneous reference for this change. `deeedae5` was faster in 8/8 paired rounds. The median paired change was -0.903 s. Each suite time is the sum of wall-clock time inside the 113 public `d/q` calls. Open-database figures average the second and third full passes in one process. Memory columns are medians of per-process peaks sampled from startup through shutdown. [Previous measurements](../2026-12-07-job-followup/README.md) · [Open-database per-query timings](retained-per-query.csv)

On its own, the reference-access change took **9.1% less time** and the join-domain change took **2.3% less time** than `84fa1e5d`. Applying the join-domain change to `602c73e4` took **2.6% less time**. The range and individual observations show how large those effects were relative to run-to-run variation.

![Time for each complete 113-query Jolt run.](job-jolt-changes.svg)

[Jolt results by commit as PNG](job-jolt-changes.png)

## Which queries changed

Against `84fa1e5d`, **93/113** individual query medians improved and **0** increased by more than 5 ms. The largest changes are shown below. The per-query and suite medians are calculated independently.

| Query | Jolt `84fa1e5d` | Jolt `deeedae5` | Change | Archived JVM `fc56446e` |
|---|---:|---:|---:|---:|
| 13d | 133.67 ms | 91.15 ms | -42.53 ms | 969.60 ms |
| 13a | 134.05 ms | 93.62 ms | -40.43 ms | 1693.54 ms |
| 13c | 92.48 ms | 59.03 ms | -33.45 ms | 29.90 ms |
| 29a | 133.22 ms | 99.77 ms | -33.45 ms | 473.61 ms |
| 13b | 95.15 ms | 62.80 ms | -32.34 ms | 255.67 ms |
| 19d | 167.84 ms | 136.82 ms | -31.02 ms | 2658.47 ms |
| 10b | 61.47 ms | 65.75 ms | +4.28 ms | 167.97 ms |
| 10a | 159.07 ms | 162.86 ms | +3.80 ms | 1059.77 ms |
| 8a | 107.15 ms | 108.97 ms | +1.82 ms | 407.77 ms |
| 8b | 105.52 ms | 107.19 ms | +1.67 ms | 19.10 ms |

### Where the savings came from

A separately instrumented Jolt REPL ran all 113 forms twice at `84fa1e5d` and `deeedae5`. Both retained passes visited the same groups and produced the same candidate counts. Initial scans took **5.594 → 4.936 s**. Publishing join-key domains took **0.628 → 0.419 s**, a **33% reduction** in that phase. Rechecking surviving candidates took 0.426 → 0.434 s, and aggregation stayed near 0.058 s. These phase clocks come from one instrumented retained pass per commit. The headline measurements use the production libraries. [Raw group counts and clocks](captures.tar.gz)

In `13d`, the first movie-info group retained 677,422 rows in both builds. Its scan fell from 33.8 to 23.3 ms and its domain projection from 8.5 to 3.8 ms. In `19d`, publishing the movie-info keys for 3,036,719 surviving rows fell from 32.1 to 14.6 ms. The largest fresh regression was `10b`, up 4.28 ms. Its instrumented first cast-info scan rose from 56.6 to 59.7 ms and yielded zero rows in both builds. `10a` rose by 3.80 ms, with the same cast-info scan accounting for most of the increase.

Cast-info still consumed 1.81 s of group scan time in the instrumented retained suite. It remains the largest group by scan time. In `8c`, the first cast-info scan produced 1,086,175 candidates. A comparison of alternative starting joins for that query would show whether a more selective path can reduce the candidate count. [Per-query measurements](per-query.csv)

## Comparison with the stored controls

| Engine | Measurement | Completed | Suite time | Time / Jolt | Peak footprint | Peak RSS |
|---|---|---:|---:|---:|---:|---:|
| Jolt `b685f6d7` | New, Dec 7 | 113/113 | 7.00 s | 1.00× | 0.428 GiB | 2.814 GiB |
| JVM Datalevin `fc56446e` | Archived, Dec 7 | 113/113 | 49.08 s | 7.01× | 2.389 GiB | 7.347 GiB |
| PostgreSQL 18.6 | Archived, Dec 7 | 113/113 | 172.43 s | 24.62× | 0.976 GiB | 0.978 GiB |
| SQLite 3.51.1 JDBC | Archived, Dec 6 | 104/113 | ≥846.09 s | ≥120.82× | 0.113 GiB | 1.006 GiB |

The archived JVM run took **7.01×** as long as Jolt and used **5.58×** its peak physical footprint and **2.61×** its peak RSS. Jolt was faster on 103/113 queries. Physical footprint is memory charged by macOS. RSS includes file-backed pages, and summing PostgreSQL process RSS can count shared mappings several times. The graph sums per-query medians for Datalevin. The table uses whole-suite medians.

The largest remaining gaps where the archived JVM was faster were `8c` (120.4 ms), `25b` (112.5 ms), `17c` (91.4 ms). These figures subtract the archived JVM median from the new Jolt median for each query. [Per-query medians](per-query.csv)

The SQLite lower bound includes nine 60 s timeouts. Its default `LIKE` produced nine other differing answers, all of which matched in the archived case-sensitive diagnostic. On the 95 queries that completed with the same answer across all engines, totals were **5.54 s Jolt**, **41.29 s JVM**, **152.04 s PostgreSQL** and **219.03 s SQLite**. The JVM receipts come from `c01d0a65`. The SQL observations originally came from `39399f68`. Both the pinned summary and the full per-query control table were checked by SHA-256 before reuse. The 95-query Datalevin totals use the median of within-run subtotals. [Control measurements and provenance](../2026-12-07-job-followup/README.md)

## Protocol and verification

The full May 2013 IMDb database contains 277,878,454 datoms. Every Jolt v0.8.33 process reopened transactional revision 21, checked its datom count and ran all 113 original query forms in registry order at the public `d/q` entry point. The process-local query structures started empty during each fresh run. The OS file cache was warm. Each build first ran a separate warmup followed by two passes on the same open database. All measured Jolt processes ran serially on the same 14-core M4 Pro with 24 GiB of RAM as the archived controls. Across 8 fresh rounds, the four experimental builds each occupied every position twice. Every immediate predecessor within a round occurred twice. The collector independently parsed and verified **5,763 returned relations from 51 complete passes** against the saved JVM EDN, including the final commit’s four fresh and three same-handle passes. Memory samples at 100 ms intervals were checked against each reported process peak. Aggregate host CPU samples every ten seconds observed a median of 1.03 logical cores from unrelated PostgreSQL activity.

Extract `captures.tar.gz` and enter `replay/`. Running `python3 collect.py OUTPUT` with Babashka available regenerates the checked per-query and suite data. Running `python3 make_report.py OUTPUT` regenerates this report, and `python3 plot_job.py OUTPUT` with Matplotlib draws the charts. To repeat the Jolt timings, copy the replay scripts, fixtures, metadata and `controls/` to a fresh directory. Save `config.example.json` as `config.json` with your checkout, Jolt binary, database and native library paths. Build all four SHAs in `commits.json` and the final SHA in `release-commit.json` with `python3 freeze.py REPOSITORY SHA`. Run `python3 source_receipts.py`, `python3 run_matrix.py --host-samples` and then `python3 confirm.py`. Both runners launch only Jolt. [Checksummed raw observations, worker probes and replay scripts](captures.tar.gz) · [All per-run totals](summary.json)
