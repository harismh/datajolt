# IMDb JOB with batched scans, paged posting checks and ordered minima

Jolt `4fce7e4c` answered all 113 original queries in **4.568 s** with the 32 MiB candidate budget and the prepared reference indexes. This is **10.74× as fast** as saved JVM `fc56446e` at **49.081 s**. Median peak charged memory was **273.2 MiB** for Jolt and **2,446.0 MiB** for the JVM. [Every process](processes.csv) · [All 113 query medians](per-query.csv)

With a **1 MiB** budget per group and the optional ordered indexes, **8 of 8** fresh Jolt processes cleared both 10× targets on the same run. Median suite time was **4.725 s** and median peak charged memory was **239.5 MiB**. The saved JVM took **10.39×** the time and used **10.21×** the memory. Preparing the ordered files took 5.976 s and added 695.3 MiB on disk. [Individual times and peaks](summary.json)

![Four-engine IMDb JOB latency by query family. Jolt is orange and JVM Datalevin is green.](job-family-latency.svg)

## Time and memory on the release

The initial sweep used four fresh Jolt processes per setting, with queries in their original order. A process reopens revision 21, then runs public `d/q` for each query. The budgets below apply to each candidate group. The operating system imposed no process memory limit. Ordered files are optional, costed separately below, and matched the same snapshot. [Release receipts](summary.json)

| Additional ordered indexes | Group budget | Total query time | Peak charged memory | JVM / Jolt time | JVM / Jolt memory | Processes meeting both 10× thresholds |
|---|---:|---:|---:|---:|---:|---:|
| None | 32 MiB | 4.568 s | 273.2 MiB | 10.74× | 8.95× | 0/4 |
| None | 4 MiB | 4.834 s | 257.8 MiB | 10.15× | 9.49× | 0/4 |
| None | 2 MiB | 4.888 s | 244.1 MiB | 10.04× | 10.02× | 2/4 |
| None | 1 MiB | 4.957 s | 235.5 MiB | 9.90× | 10.39× | 0/4 |
| Full | 32 MiB | 4.382 s | 274.3 MiB | 11.20× | 8.92× | 0/4 |
| Full | 4 MiB | 4.590 s | 249.3 MiB | 10.69× | 9.81× | 0/4 |
| Full | 2 MiB | 4.659 s | 245.5 MiB | 10.54× | 9.96× | 2/4 |
| Full | 1 MiB | 4.724 s | 238.0 MiB | 10.39× | 10.28× | 4/4 |

We ran four additional fresh processes for each 1 and 2 MiB setting. Across both series with reference indexes alone at 2 MiB, **2/8** runs met the simultaneous thresholds of 4.908 s and 244.6 MiB. The medians were **4.901 s** and **245.3 MiB**. [Individual repetitions](processes.csv)

The chart uses the 32 MiB setting with the reference indexes alone. Family bars sum the individual query medians. The suite totals use the median of each process’s sum. The figures use the saved PostgreSQL 18.6 and SQLite 3.51.1 controls. Hatching counts SQLite timeouts at 60 seconds and open circles mark different completed answers. [All 113 queries on the four engines](job-query-latency.svg) · [Previous four-engine data](../2026-12-07-job-scan-experiments/README.md)

## What each Sol experiment changed

| Experiment and measured SHA | 32 MiB, Jolt `4f64432b` → experiment | 1 MiB, Jolt `4f64432b` → experiment |
|---|---:|---:|
| JOLT-125, paged posting checks, `dd928e76` | 5.794 → 5.644 s | 6.413 → 6.387 s |
| JOLT-125, reversed query order, `dd928e76` | 5.744 → 5.664 s | 6.510 → 6.439 s |
| JOLT-126, complete ordered witnesses, `3a984d47` | 5.728 → 5.612 s | 6.329 → 6.159 s |
| JOLT-126, ordered prefixes alone, `3a984d47` | 5.728 → 5.914 s | 6.329 → 6.560 s |
| JOLT-127, batched reference predicates, `f5a350ed` | 5.851 → 4.770 s | 6.525 → 5.115 s |
| JOLT-125 and JOLT-127 together, `93ef1a83` | 5.851 → 4.535 s | 6.525 → 5.021 s |

In matched runs, the integrated reference-index configuration at 32 MiB improved 95/113 individual query medians and 29/33 family totals against `4f64432b`. The combined operator code in that comparison is identical to `4fce7e4c`. [Per-query timings](per-query.csv)

**Paged posting verification.** The reader checks the offset slices and 4 KiB posting pages touched by each lookup before it emits the first row. A corrupt late page can fall back without duplicates. Legacy files still use the checks from their original format. First-use validation read 94,980,360 bytes at `dd928e76` versus 187,769,912 bytes at `4f64432b`. At the default budget the change saved time in both query orders. The six new posting files occupy 188,901,960 bytes, an increase of 971,280 bytes. The 17 range files were byte-identical. [Index implementation](../../../../examples/jolt/full/ref_access.hpp) · [Instrumentation and corruption probes](captures.tar.gz)

**Batched reference predicates.** The executor intersects the presence bits of required columns in groups of up to 64 rows, checks the reference keys and evaluates residual predicates on surviving rows. A singleton equality can compare keys with NEON, SSE2 or scalar code. The M4 Pro timings exercised NEON and the scalar tail. In the separate singleton-only retained probe, timings varied from 1.1% longer to 2.1% shorter by budget. The measured suite gain includes the presence-mask and multi-key paths. The earlier transactional prototype `d0542e70` used C++20 helpers. The measured `f5a350ed` also builds through the public C++17 entry point. [Packed comparisons](../../../../examples/jolt/full/packed_scan.hpp) · [C++17 edge-case tests](../../../../examples/jolt/full/test_job_parallel_scan.cpp)

**Bounded ordered minima.** An opt-in file for each eligible scalar attribute records its least 256 rows in value order. The executor tries to establish a complete join for each projected minimum independently. It falls back after 4,096 row checks or 256 seeks. It found a complete early answer for 2/113 queries on the first instrumented pass. On the isolated candidate, `8c` and `17f` supplied the largest reductions. The independent generated cycle improved from 64.0 ms to 0.18 ms. The absent-witness control ran in 0.236 ms versus 0.214 ms at the parent. [Ordered index implementation](../../../../examples/jolt/full/ordered_minimum.hpp) · [REPL fixture](../../../../examples/jolt/full/ordered-min-fixture.clj)

On the original dataset the 49 scalar prefixes took 102,667 bytes and 20 exact reverse-posting files took 728,971,024 bytes. Preparation took 5.976 s inside the native call and reached 557.3 MiB of peak process footprint in that run. The fixed zero-reverse-byte configuration prepared exactly the same prefixes and was slower across the complete suite at both standard budgets. Query timings exclude this explicit preparation. The configured reader verifies snapshot and column identity and keeps its work bounded when a file is missing. [Preparation receipts](captures.tar.gz)

## Checks outside the timed JOB workload

The following independent data use Jolt `4f64432b` and `93ef1a83` with the two storage and scan changes. The DSB SF1 sample uses 15 retail templates and three parameter streams. Each generated station/reading fixture checks eight query forms, including sparse selection and missing matches, plus multiplicity across close and reopen. Each table cell is the median of four fresh process totals. [All clock samples](independent-workloads.json)

| Workload | Group budget | `4f64432b` | `93ef1a83` |
|---|---:|---:|---:|
| DSB SF1, 45 queries | 32 MiB | 4.161 s | 4.036 s |
| 1,048,563 rows, below worker threshold | 4 MiB | 0.138 s | 0.110 s |
| 2,274,099 rows, separate seed | 4 MiB | 0.254 s | 0.197 s |
| 3,145,728 rows | 32 MiB | 0.349 s | 0.272 s |
| 1,183,744 rows with wide references | 32 MiB | 0.431 s | 0.431 s |

An exploratory held-out comparison of the posting change alone sped up skewed lookups but took longer on dense forms that performed zero posting-page checks. The combined revision’s wide-reference timings remained within 1% on this independently rerun layout. The full suite, retained operator clocks and independent layouts each measure different parts of the change. [All raw observations](captures.tar.gz)

Independent Python join enumeration produced 75 query variants on each of three seeded graph databases. Jolt `4f64432b` and `4fce7e4c` matched all **900** results across fresh and reopened connections. The cases include empty joins, ties, cycles, rewrites of clause order and minima from different joined rows. A separate C++17 oracle matched 192 randomly selected ranges on reopened posting indexes. Sol also tested deliberately corrupted pages, parallel readers, predicate exceptions, spills, historical snapshots across a concurrent writer and 8-byte references. [Seeds, scripts and logs](captures.tar.gz)

## Measurement and reproduction

The host was a 14-core Apple M4 Pro with 24 GiB RAM. All new timings used Jolt v0.8.33, the same DLMDB library, public query forms and 277,878,454-datom database. Each process timer spans query evaluation and result realization, with opening and answer checks outside that timer. The group caps allow bounded spill files. Peak macOS physical footprint was sampled over the engine process tree every 100 ms. Peak RSS, which also counts resident file-backed mappings, is in the process table. Both indexes and source commits have recorded hashes. Each new relation was checked against the saved JVM rows in the live REPL and independently rechecked from its capture. There are **168 matched fresh processes** and **19,662 verified JOB query results** including the separate retained diagnostics. [Per-process measurements](processes.csv) · [Source and runtime receipts](summary.json)

The combined measurement at `0bc4b332` and `4fce7e4c` had identical executable code in the native query library. The subsequent commits updated the format fixture, added the ordered-minimum REPL fixture and corrected the offline preparation CLI’s byte totals. The `4fce7e4c` tables above come from fresh measurements of that SHA. These revisions all used Jolt v0.8.33 and the same foreign call into the C++ executor. [Technical write-up](../2026-12-06-four-engines/jolt-jvm-design.md)

To rerun, use the [transactional JOB loader](../../../../examples/jolt/parity/transactional-job/README.md) and the Jolt and native library paths from the [port guide](../../../../examples/jolt/README.md). Extract the capture archive. The standalone runner is `replay/measure.py`. It selects `jolt fresh` or `jolt live`, accepts the full SHA, project, store, runtime and libraries, and writes query rows plus sampled memory. Use `DATALEVIN_JOLT_CANDIDATE_BYTES` for the per-group budget and `DATALEVIN_JOLT_REF_INDEX_DIR` for the snapshot’s prepared reference indexes. To recreate the optional files, use a fresh `DATALEVIN_JOLT_ORDERED_MIN_DIR`, load `full/prepare-ordered-min.clj` from the Jolt project and call `prepare-ordered-min/prepare!` on the reopened store. Setting `DATALEVIN_JOLT_ORDERED_MIN_REVERSE_BYTES=0` during preparation selects the prefix-only comparison. [Original query results and replay tools](captures.tar.gz)
