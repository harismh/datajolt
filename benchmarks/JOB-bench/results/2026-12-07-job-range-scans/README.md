# IMDb JOB with bounded reference scans and persistent range summaries

Jolt Datalevin `b4480dfc` answered all **113 original queries** in **6.346 s**, compared with **6.856 s** at `20dff38b` in the same eight rounds. It took **7.4% less time** and finished faster in **8/8** paired rounds. The saved original Datalevin JVM `fc56446e` took **49.081 s**, giving Jolt **7.73× the query speed**. Median peak charged memory was **278.0 MiB** for Jolt and **2,446.0 MiB** for the JVM. The JVM used **8.80×** as much charged memory. Only Jolt ran in this experiment. [Suite and process measurements](summary.json) · [All 113 per-query timings](per-query.csv)

## What changed

`510e62f6` uses the existing membership bitmap on scans of packed 32-bit reference columns. For a mostly populated column it tests the candidate value against bound join keys before reading its presence bit. Columns with many holes check occupancy first. Both paths keep the residual predicates. The choice depends on the column's occupied fraction and the bound-key representation. It allocates no additional bitmap. [Scan implementation](../../../../examples/jolt/full/query.cpp) · [Scattered-key regression](../../../../examples/jolt/full/test_job_sparse_ref.cpp)

Separate instrumented builds of `20dff38b` and `b4480dfc` ran all 113 queries twice and matched every saved answer. On 31a and 31c, they recorded the same 35,618,630 and 35,785,542 reference-value reads. The reordered check needed only 20,391 and 24,930 presence tests, preserving all 203 and 241 survivors. An experimental contiguous bitmap added 109,504 and 178,088 bytes on these cases and did not give a repeatable suite advantage. The shipped change reuses the existing bitmap. [Physical operation counts](scan-counts.json) · [Raw traces and profiling script](captures.tar.gz)

`8a8bb960` saves each eligible reference column’s minimum and maximum for blocks of 1,024 rows. A new process maps the checksummed summary for the same snapshot and column from the configured reference-index directory. Stale, corrupt and missing entries fall back to computing the bounds from the column. Missing stable source identity keeps the summary private. The executor chooses both operations from the physical column and join domain without any JOB query identifiers or schema names. [Range implementation](../../../../examples/jolt/full/ref_access.hpp) · [Replacement, skew, corruption and concurrency checks](../../../../examples/jolt/full/test_zone_summary.cpp)

## Component measurements

| Jolt change | Commit | Fresh median | Fresh range | Open database, two-pass mean | Peak charged | Peak RSS |
| --- | --- | --- | --- | --- | --- | --- |
| Previous Jolt | `20dff38b` | 6.856 s | 6.842–6.903 s | 5.660 s | 275.7 MiB | 2.828 GiB |
| Selective scan | `510e62f6` | 6.725 s | 6.701–6.812 s | 5.553 s | 275.7 MiB | 2.828 GiB |
| Persistent ranges | `8a8bb960` | 6.486 s | 6.468–6.536 s | 5.629 s | 274.2 MiB | 2.764 GiB |
| Both changes | `b4480dfc` | 6.346 s | 6.331–6.423 s | 5.486 s | 278.0 MiB | 2.768 GiB |

The eight repetitions for each version used new Jolt processes and a primed shared OS file cache. The earlier publication recorded 7.032 s for `20dff38b` in a different series. The table uses the contemporaneous run and the same native binary for that commit. [Earlier observations](../2026-12-07-job-joins-mapped/README.md) · [Retained per-query times](retained-per-query.csv)

![Times of the eight fresh processes for each commit.](job-jolt-changes.svg)

## How broadly the gains carried

| Included queries | Count | `20dff38b` | `b4480dfc` | Seconds saved | Paired wins |
| --- | --- | --- | --- | --- | --- |
| All original queries | 113 | 6.856 s | 6.346 s | +0.511 s | 8/8 |
| Remove 31a and 31c | 111 | 6.604 s | 6.178 s | +0.426 s | 8/8 |
| Remove 7a, 19a, 25b, 31a and 31c | 108 | 5.917 s | 5.729 s | +0.188 s | 8/8 |
| Remove all variants of families 7, 19, 25 and 31 | 100 | 5.155 s | 4.976 s | +0.178 s | 8/8 |

| Change compared with `20dff38b` | Commit | Seconds saved, whole suite | Seconds saved outside four families | Families faster | Queries faster |
| --- | --- | --- | --- | --- | --- |
| Selective scan | `510e62f6` | +0.131 s | +0.050 s | 17/33 | 53/113 |
| Persistent ranges | `8a8bb960` | +0.370 s | +0.126 s | 23/33 | 72/113 |
| Both changes | `b4480dfc` | +0.511 s | +0.178 s | 27/33 | 79/113 |

Timing improved in **79/113 queries**, and the median family total improved in **27/33 families**. Weighting queries equally by taking the geometric mean of their individual speed ratios gives **1.070×**. Across families, **13** saved over 5 ms and **0** cost over 5 ms. The three exclusion sets were chosen before the workers returned their changes. Each subset and family is summed within the process before taking the median. [Subset measurements for every component](subset-times.csv) · [All 33 families and both same-handle passes](family-times.csv)

![Milliseconds saved or added across all 33 JOB families.](job-family-changes.svg)

The four previously profiled families had the four largest savings, 19 (88.9 ms), 31 (82.1 ms), 25 (77.7 ms), 7 (77.0 ms). Families with the largest increases were 20 (2.0 ms), 23 (1.4 ms), 3 (0.7 ms), 18 (0.5 ms). The largest individual increases were 23b (+1.5 ms), 18c (+1.1 ms), 6f (+0.9 ms), 12b (+0.8 ms), 20a (+0.8 ms), 3a (+0.8 ms). Durations of very fast queries are sensitive to process and scheduler variation. [Per-query results](per-query.csv)

| Diagnostic query | `20dff38b` | `b4480dfc` | Change in median |
| --- | --- | --- | --- |
| 31a | 125.1 ms | 84.9 ms | -40.2 ms |
| 31c | 127.2 ms | 86.7 ms | -40.5 ms |
| 19a | 264.6 ms | 182.9 ms | -81.7 ms |
| 7a | 203.7 ms | 127.3 ms | -76.4 ms |
| 25b | 217.2 ms | 139.8 ms | -77.4 ms |

## Different query orders and a second schema

| Workload | Fresh processes per commit | `20dff38b` | `b4480dfc` | Observed change | Paired wins |
| --- | --- | --- | --- | --- | --- |
| All 113 JOB queries in reverse order | 2 | 7.062 s | 6.497 s | 8.0% less time | 2/2 |
| All 113 JOB queries in fixed shuffled order | 2 | 7.013 s | 6.508 s | 7.2% less time | 2/2 |
| DSB SF1, 45 queries across 15 templates | 4 | 4.208 s | 4.203 s | 0.1% less time | 2/4 |

The reverse and shuffled JOB runs preserve all 113 original forms and expected answers. Each process starts with its own directory of links to the same prepared index files. The DSB sample was reserved before the implementations were available. It uses 15 templates with parameter streams 0, 15 and 31 from a 139,693,211-datom retail database at revision 24. Its comparison covers these 45 forms. The verified fresh DSB timings were 4.187, 4.240, 4.196, 4.219 s at `20dff38b` and 4.242, 4.174, 4.197, 4.209 s at `b4480dfc`. Of the 45 parameter cases, 20 produced a non-null projected value. Across the 15 templates, 12 had a lower fresh median at `b4480dfc`. The two revisions split the four paired rounds, and the difference between their suite medians was under 5 ms. DSB created 0 range files on these forms. [Workload definitions, individual runs and hashes](generality.json)

A separate synthetic telemetry fixture exercised clustered, scattered and highly skewed references, holes, empty joins, permuted clauses and renamed variables. It used 300,017 readings per snapshot and included IDs above 32 bits. An independent Python oracle computed the three projected minima. Each of the four Jolt executors matched 240 public results, from first use and a fresh reopen. The wider IDs also exercise the ordinary fallback. On this separate schema, the narrow-key workload exercised the persistent summaries and prepared 14,760 bytes of range files. In a follow-up with eight paired fresh processes per key width, the narrow layout went from **58.56 to 47.48 ms** for 30 queries (8/8 paired wins). The wide layout went from **88.51 to 87.96 ms** (4/8), with 0 bytes of range files. [Paired synthetic results](telemetry-pairs.json) · [Oracles, original forms and REPL transcripts](captures.tar.gz)

## Index preparation and memory

| Commit | Posting files | Range files | All files | Empty directory, one pass | Fresh reopen, one pass | Seed peak charged |
| --- | --- | --- | --- | --- | --- | --- |
| `20dff38b` | 6 | 0 | 179.22 MiB | 14.450 s | 6.910 s | 442.4 MiB |
| `510e62f6` | 6 | 0 | 179.22 MiB | 13.935 s | 6.743 s | 441.7 MiB |
| `8a8bb960` | 6 | 17 | 181.67 MiB | 11.021 s | 6.492 s | 444.8 MiB |
| `b4480dfc` | 6 | 17 | 181.67 MiB | 6.914 s | 6.336 s | 444.4 MiB |

The 17 range files at `b4480dfc` add **2,566,504 bytes on disk** to the six posting files. The files retained their hashes, inodes and modification times after reopen. A live transaction in a separate process exposed all 17 range mappings, with zero range rebuilds. The four builds read the same six posting-file inodes, and the two range builds read the same 17 range-file inodes. The updated writer zeroes reserved identity bytes and remains compatible with files created by the earlier writer. A separate comparison verified every payload and all meaningful header bytes before linking the prepared files. Seeding and the first verification reopen are separate single observations. Filesystem caching and concurrent development during preparation limit comparisons of those one-off times. [Preparation observations](summary.json) · [File hashes and open-handle evidence](captures.tar.gz)

Across the eight fresh processes, Jolt `b4480dfc` used **2.768 GiB** peak RSS versus **7.347 GiB** for JVM `fc56446e`, a **2.65×** ratio. The previous Jolt commit used **275.7 MiB** of peak charged memory, so the measured fresh-process change at the default cap was **+2.3 MiB**. RSS includes resident database and index pages. macOS physical footprint measures memory charged to the process.

| Candidate cap per group | Fresh median | Peak charged | Speed vs JVM | Charged memory reduction vs JVM |
| --- | --- | --- | --- | --- |
| 32 MiB (default) | 6.377 s | 277.5 MiB | 7.70× | 8.82× |
| 1 MiB | 6.847 s | 234.6 MiB | 7.17× | 10.43× |

The budget comparison used four fresh runs per cap on the same `b4480dfc` binary, plus a three-pass REPL at each cap. The simultaneous 10× thresholds are 4.908 s and 244.6 MiB. Batched writes for spilled candidates are queued as JOLT-115. [Memory-budget results](memory-budget.json) · [Budget timings by query](memory-budget-per-query.csv) · [Jolt board](../../../../examples/jolt/board.json)

![Speed and charged-memory ratios versus the saved JVM.](job-targets.svg)

## Four-engine chart

![IMDb JOB time by query family, with Jolt in orange and JVM in green.](job-family-latency.svg)

The charts reuse the saved JVM, PostgreSQL 18.6 and SQLite 3.51.1 measurements on this M4 Pro. SQLite has nine 60-second cutoffs and nine completed queries whose default LIKE semantics returned different answers. Family bars sum per-query medians. The headline sums each process's clocks and then takes the suite median. [All 113 queries as SVG](job-query-latency.svg) · [Family chart as PNG](job-family-latency.png) · [All variants as PNG](job-query-latency.png) · [Control provenance](../2026-12-07-job-followup/README.md)

## Reproducing the measurements

The 14-core Apple M4 Pro used 24 GiB RAM, Jolt v0.8.33 and the same native build flags for all four commits. Every timed JOB process reopened transactional revision 21 with 277,878,454 datoms. Query time includes public `d/q` and result realization. Opening the process, verifying answers and writing results are outside that clock. Fresh processes ran serially in balanced order, each revision occurring equally often in each position and after every other revision. Peak memory covers the whole process, sampled at 100 ms intervals. The captures include kernel high-water marks and faults. The unchanged database, executable, libraries and original archived controls have recorded SHA-256 hashes.

The primary comparison independently verified **4,972 results** across **44 full passes**. The cap comparison added **1,582** results. Further independent checks read the saved rows for **904** reordered JOB, **540** DSB and **2,880** telemetry results including the paired runs. [Raw observations, checksums and replay programs](captures.tar.gz) · [Technical write-up and commit timeline](../2026-12-06-four-engines/jolt-jvm-design.md)

To reproduce the tables from the archive, enter the extracted `replay/` directory, then run `python3 collect.py OUTPUT`, `python3 memory_budget.py collect OUTPUT`, `python3 coverage.py OUTPUT`, `python3 telemetry_pairs.py collect OUTPUT` and `bb verify-heldout.clj .`. The raw answer checks require Babashka. Use `python3 make_report.py OUTPUT` and `python3 plot_job.py OUTPUT` to regenerate the report and graphics with Matplotlib.

For new observations, use an empty experiment directory, the supplied scripts and input forms, the recorded JOB and DSB snapshots, Jolt v0.8.33, and native DLMDB. Point the sample configuration at those files, freeze each listed SHA using `freeze.py`, and run `source_receipts.py`, `prepare.py`, `share_indexes.py` and `check_mapped.py`. Then run `run_matrix.py --host-samples`, `memory_budget.py run`, `reorder.py`, `dsb.py`, `independent_fixture.py`, `telemetry.py` and `telemetry_pairs.py`. The separate `scan_counters.py` build reproduces the operation counts. [Transactional JOB fixture](../../../../examples/jolt/parity/transactional-job/README.md)
