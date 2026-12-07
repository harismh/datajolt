# IMDb JOB on Jolt, JVM Datalevin, PostgreSQL and SQLite

On the full 113-query IMDb JOB, transactional Jolt Datalevin `e3d9cc19` took **11.38 s**, JVM Datalevin `fc56446e` took **49.10 s**, and PostgreSQL 18.6 took **172.43 s**. SQLite's 60-second cutoff gives a suite lower bound of **846.09 s**. PostgreSQL was measured on December 7, 2026. The other engines were measured on December 6 on the same Apple M4 Pro. [Per-query data](per-query.csv) · [Machine-readable results](summary.json)

| Engine | Queries completed | Retained query time (s) | Time / Jolt | Peak physical footprint (GiB) | Footprint / Jolt | Peak sampled RSS (GiB) | RSS / Jolt |
|---|---:|---:|---:|---:|---:|---:|---:|
| Jolt Datalevin `e3d9cc19` | 113/113 | 11.38 | 1.00× | 0.469 | 1.00× | 2.854 | 1.00× |
| JVM Datalevin `fc56446e` | 113/113 | 49.10 | 4.32× | 2.510 | 5.36× | 7.496 | 2.63× |
| PostgreSQL 18.6 | 113/113 | 172.43 | 15.15× | 0.976 | 2.08× | 0.978 | 0.34× |
| SQLite 3.51.1 (JDBC) | 104/113 | ≥846.09 | ≥74.36× | 0.113 | 0.24× | 1.006 | 0.35× |

Ratios divide each engine's measurement by transactional Jolt's. A time ratio of 2× means Jolt finished in half the time. SQLite's lower bound includes the 60-second cutoff once for each timeout. Its 104 completed queries account for 306.09 seconds.

![Log-scale comparison of retained times across 33 query families. Hatched SQLite bars include timeouts.](job-family-latency.svg)

[View all 113 individual queries](job-query-latency.svg) · [Download the family chart as a PNG](job-family-latency.png)

## Comparing matching answers

All 113 Jolt relations matched the fresh JVM relations and the saved Datalog answers. Both returned 108 nonempty relations and 5 empty relations. The PostgreSQL run matched the fresh Datalog answers on all 113 after expanding the fixed or repeated columns in the original SELECTs and treating empty ungrouped aggregates as SQL NULL rows. SQLite hit the timeout on **8c, 8d, 10c, 15c, 15d, 23a, 23b, 23c, 28c**. Its default ASCII case-insensitive `LIKE` returned different values on **9a, 9c, 13b, 17d, 19a, 19c, 24a, 24b, 29c**. With case-sensitive `LIKE`, 9 of those 9 results matched in a separate diagnostic run. The reported SQLite timing uses the original default. [Full rows and raw observations](captures.tar.gz)

These are the exact time ratios over the **95 queries** that finished with matching answers on all four engines.

| Engine | Sum on matching queries (s) | Time / Jolt on the same queries |
|---|---:|---:|
| Jolt Datalevin `e3d9cc19` | 9.34 | 1.00× |
| JVM Datalevin `fc56446e` | 41.99 | 4.50× |
| PostgreSQL 18.6 | 152.04 | 16.28× |
| SQLite 3.51.1 (JDBC) | 219.03 | 23.46× |

## Memory

The physical footprint column reports peak memory charged to each running engine by macOS. The sampler summed concurrent processes every 100 ms through startup, query execution, result checking and close. For PostgreSQL it included the private server, its workers and the connected `psql` client. For SQLite it included the embedded engine and the JDBC JVM. Jolt and JVM Datalevin were each embedded in their respective run processes.

Clean file-backed pages, including much of a memory-mapped index, generally fall outside the physical-footprint ledger. RSS includes resident mappings. Summing PostgreSQL process RSS can count shared pages more than once. The raw captures contain the sample series, exact byte totals and each timed command's own high-water marks. [Memory samples and process measurements](captures.tar.gz)

## Protocol

The input was the May 2013 IMDb JOB corpus. The two SQL databases contained 74,190,187 rows across the same 21 tables, with every table count independently checked on each reopened database. The Jolt transactional store contained 277,878,454 facts at revision 21 from the original CSV loader. Each engine ran the same 113 query variants in the benchmark's lexicographic execution order. The graphs arrange them by numeric family for reading. [Original JOB benchmark](../../README.md) · [Jolt transactional loader](../../../../examples/jolt/parity/transactional-job/README.md)

Each engine ran a complete warmup, then a retained pass in a fresh query process. PostgreSQL kept its dedicated server across the two client passes. Engines ran their measured passes sequentially on the 14-core Apple M4 Pro with 24 GiB RAM and macOS 27.0.1. The file cache was warm. The upstream README reports instrumented preparation and execution, including PostgreSQL 18.6. This chart measures returned query results on the versions listed above. There was one retained timing per engine. Query totals exclude startup, data loading, printing and comparison against expected answers.

- Jolt Datalevin `e3d9cc19c9ca5b9f05c66aa03622ff552b967d91` ran Jolt v0.8.33. The native executor was rebuilt from that commit. Public `d/q` ran against the reopened, indexed snapshot immediately following the original bulk load. At this commit, ordinary subsequent updates switch that revision to the generic evaluator. [Transactional store and query paths](../../../../examples/jolt/parity/transactional-job/README.md)
- JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` ran original `d/q` with a 6 GiB maximum heap, seed 397, whole-query result caching disabled and a fresh plan cache before every call. The runner checked every query form against the original registry.
- Homebrew PostgreSQL 18.6 ran the original SELECTs over one local Unix socket. After a warmup, the measured client opened a new connection to the same server. The timed interval included planning, execution and returning the projected row. The cluster used C collation, 128 MiB shared buffers, 4 MiB work memory and up to two parallel workers per gather. The supplied schema, secondary indexes and all 21 CSV hashes were verified. A post-load `VACUUM (ANALYZE)` finished before the measured sequence. Autovacuum remained enabled. Its counters for the 21 user tables were stable across each pass. The reloaded database had 74,190,187 rows and 44 indexes. [Versioned Homebrew formula](https://github.com/homebrew/homebrew-core/blob/cfcff3a10a12cd2316d0f66301cc717cb8238539/Formula/p/postgresql@18.rb)
- SQLite 3.51.1 used the published sqlite-jdbc 3.51.1.0 driver, WAL, a 1 GiB mmap setting and a 60-second per-query cutoff. Its JDBC harness used a 384 MiB maximum Java heap. The timer covered the original SELECT through result consumption.

## PostgreSQL 18.6 and the published result

The upstream README reports **135.17 s** for PostgreSQL 18.6 across 113 queries, comprising 1.48 s planning and 133.69 s execution. Using its `EXPLAIN (ANALYZE, TIMING OFF, FORMAT JSON)` protocol on this host gave **214.67 s**, comprising **1.02 s** planning and **213.65 s** execution. The chart uses the **172.43 s** measured by executing and returning the results of all 113 SELECTs. [Upstream JOB results](https://github.com/datalevin/datalevin/blob/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/JOB-bench/README.md#results) · [Local observations](captures.tar.gz)

For comparison, the December 6 report at `55957660` measured **106.57 s** and **0.554 GiB** on PostgreSQL 17.12. Each release used its own analyzed database and ran on a different day.

## Reusing the same open Datalevin process

To measure how runtime warmup affects the Jolt–JVM comparison, each engine also opened its transactional database once, ran all 113 queries as warmup, then ran two measured passes in the same REPL and read view. The JVM kept result caching disabled, cleared the plan cache before each query and used seeds 397 and 396 for the two measured passes. All 678 result relations across the two engines and three passes matched the expected answers.

| Engine | First measured pass (s) | Second measured pass (s) | Mean (s) | Peak footprint over three passes (GiB) |
|---|---:|---:|---:|---:|
| Jolt Datalevin `e3d9cc19` | 10.17 | 10.16 | 10.16 | 0.487 |
| JVM Datalevin `fc56446e` | 44.60 | 46.70 | 45.65 | 2.748 |

The JVM/Jolt time ratio was **4.49×** with the processes kept open and **4.32×** in the four-engine fresh-process comparison. [Raw results for all passes](captures.tar.gz)

## Immutable Jolt control

On the same Jolt commit, the standalone immutable column layout completed the 113 queries in **11.33 s**, with a peak physical footprint of **0.472 GiB** and peak sampled RSS of **2.851 GiB**. It used the same original query forms, fresh-process protocol and row checks. The four-engine chart uses the transactional store. [Immutable JOB implementation](../../../../examples/jolt/full/README.md)

## Jolt and JVM implementation differences

Sol’s source review traces all 113 original forms through the shared parser into Jolt’s native minimum executor. The technical write-up ranks the likely contributors to the speedup and follows the port from the first compiling parser through the `2a` failure and fix to the first full IMDb run. [Design differences and commit timeline](jolt-jvm-design.md) · [Historical REPL observations](history-repl.json)

The December 7 follow-up measured the earlier commit, each query-engine change alone and both changes together. It also timed the C++ entry inside all 113 public Jolt queries and ran a matched Jolt native-region experiment. [Full follow-up](../2026-12-07-query-performance/README.md) · [Compiler analysis](jolt-jvm-design.md)
