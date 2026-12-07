# IMDb JOB after the reference-scan and semijoin changes

The subsequent run measured join ordering, string predicates and sparse reference scans across six Jolt builds and reran original JVM Datalevin. The chart includes the earlier PostgreSQL 18.6 and SQLite runs from this host. [Subsequent JOB measurements and charts](../2026-12-07-job-followup/README.md)

Across all 113 original queries on reopened transactional IMDb, Jolt Datalevin `f803c0fa` took **8.90 s**, down from **11.25 s** at `e3d9cc19` (**1.26×**, **20.9% less time**). Original JVM Datalevin `fc56446e` took **50.19 s** on the same host, a **5.64×** time ratio. All four Jolt builds matched every answer, including the five empty relations. [Per-query medians](per-query.csv) · [All observations](captures.tar.gz)

Sol and Luna changed two C++ operators in the Jolt port. The Jolt compiler stayed at v0.8.33 throughout. A separate experiment measured a **9.51×** improvement from compiling the same Jolt loop as a native region on preloaded IMDb arrays. In production, 99.11% of warm public query time elapsed inside C++. Giving Jolt and JDK 25 the same native binary and the same 113 plans produced **7.629 s** and **7.606 s**, respectively, on the immutable snapshot. [Compiler report and timeline](../2026-12-06-four-engines/jolt-jvm-design.md) · [Matched filter](compiler/README.md) · [Matched Jolt and JDK calls](compiler/host-ffi/README.md)

## Fresh-process latency and memory

Each time is the median of four independent sums of 113 public query times. The range spans the four sums. Each memory figure is the median of the four per-process peaks, including startup, validation and close. Peak physical footprint measures memory charged by macOS. RSS also includes resident file mappings.

| Engine and change | Median time | Range | Peak footprint | Peak RSS |
|---|---:|---:|---:|---:|
| Jolt `e3d9cc19` | 11.247 s | 11.240–11.540 s | 0.470 GiB | 2.854 GiB |
| Jolt · reference scan `a3586bae` | 9.113 s | 9.098–9.136 s | 0.463 GiB | 2.853 GiB |
| Jolt · worklist `3a89dbb2` | 11.085 s | 11.073–11.118 s | 0.473 GiB | 2.855 GiB |
| Jolt · both changes `f803c0fa` | 8.901 s | 8.861–8.908 s | 0.473 GiB | 2.855 GiB |
| JVM Datalevin `fc56446e` | 50.192 s | 48.584–50.719 s | 2.497 GiB | 7.075 GiB |

The combined build took less time on **42/113** per-query medians against Jolt `e3d9cc19` and **100/113** against JVM `fc56446e`. JVM peak charged memory was **5.28×** the combined Jolt measurement. Median peak RSS was **2.48×**. Across the individual query medians, the savings totaled 2.470 s and the increases totaled 0.106 s. Only 4 queries increased by more than 5 ms. Per-query medians and median suite totals are calculated separately. [Machine-readable measurements and ranges](summary.json)

## What changed

- **JOLT-97, Sol.** The original first scan of `17e` walked 36,244,344 cast rows with 24,646 eligible movie IDs. The new inner loop tests presence and membership directly in the mapped 32-bit mandatory reference column. Only surviving rows reach the remaining predicates. Sparse lookups, optional or shifted references and wide encodings retain their existing paths. At `a3586bae`, the suite used **19.0% less time** than `e3d9cc19`. The scan uses the existing domain bitmap and mapped reference column. [Reference scan](../../../../examples/jolt/full/query.cpp#L1109) · [Storage and value regression checks](../../../../examples/jolt/full/test_job_ref.cpp)
- **JOLT-98, Luna.** Groups publish the names of the join domains they narrow. The worklist revisits already-initialized consumers of those domains. A separate counter on the reference-scan implementation observed **3,319 → 1,548 filter invocations** on the 108 nonempty queries per pass. The counter prints after successful reduction. The worker checked all 113 results. The standalone worklist at `3a89dbb2` used **1.4% less time** than `e3d9cc19`. Adding it to `a3586bae` reduced the median by a further **213 ms (2.3%)**. This is a wall-time comparison of complete runs. [Worklist and greedy first pass](../../../../examples/jolt/full/query.cpp#L1148) · [Instrumented source differences and counts](captures.tar.gz)

The individual and combined runs hold the runtime, dataset, query order, database format and read API constant. Both stages affect the rows seen by later operators, so the combined build was measured directly.

## Which queries moved

The following rows show the six largest absolute savings, the three largest increases where present, and `17e` and `8c` as controls. Each figure is the median of four fresh-process observations in milliseconds.

| Query | Jolt `e3d9cc19` | Jolt `f803c0fa` | Change | JVM `fc56446e` |
|---|---:|---:|---:|---:|
| 17e | 315.6 | 86.4 | -229.2 | 6.2 |
| 16b | 338.9 | 113.9 | -225.0 | 3605.8 |
| 6f | 278.9 | 75.0 | -203.9 | 2783.6 |
| 17f | 365.7 | 163.6 | -202.1 | 497.9 |
| 17a | 345.7 | 146.3 | -199.4 | 1564.7 |
| 17d | 334.2 | 137.9 | -196.3 | 1425.6 |
| 31c | 229.5 | 239.4 | +9.9 | 110.6 |
| 31a | 228.0 | 236.4 | +8.4 | 357.2 |
| 30c | 224.6 | 232.7 | +8.2 | 412.1 |
| 8c | 197.4 | 159.6 | -37.8 | 16.0 |

## Keeping the REPL open

The same-process control runs a full warmup and then two measured passes over the open view. For each pass, the JVM clears the physical plan cache before every query and disables result caching.

| Engine | Pass 1 | Pass 2 | Mean |
|---|---:|---:|---:|
| Jolt `e3d9cc19` | 10.048 s | 10.095 s | 10.071 s |
| Jolt `f803c0fa` | 7.753 s | 7.702 s | 7.727 s |
| JVM `fc56446e` | 49.191 s | 52.489 s | 50.840 s |

## Protocol and replay

The measurements ran sequentially on December 7, 2026, on a 14-core Apple M4 Pro with 24 GiB RAM and macOS 27.0.1. The original 21 CSV loads created Jolt revision 21 with 277,878,454 facts. All Jolt builds reopened the same private APFS clone. The original JVM reopened a clone of its own full database. The query order, original Datalog forms and expected relations match the previous four-engine study. Every JVM call checked its query against the pinned upstream registry. Unchanged SQL reference results are in the preceding study. [Original loader receipt](../../../../examples/jolt/parity/transactional-job/original-verified.edn) · [Four-engine study including PostgreSQL 18.6 and SQLite](../2026-12-06-four-engines/README.md)

The native builds used the same transactional compiler script, Apple Clang 21 with `-O3`, and the same DLMDB library. Each Jolt build had a full warmup. The four timed rounds rotated all four builds so each occupied every position once. Each measurement started a new Jolt REPL and a new read transaction. The file cache remained warm. The JVM ran one warmup and two retained passes in a single REPL, followed by four fresh-process measurements with its 6 GiB maximum heap and fixed seed 397. Whole-query caching was disabled and the plan cache was cleared before each call. Memory was sampled at 100 ms. The JVM and Jolt used the same public-call timing boundary from query submission to result collection.

The archive contains the EDN forms and oracle, every returned row and elapsed time, sampled memory, source and library hashes, the experiment schedule, and the per-query native clocks. Extract `replay/`, copy `environment.example.json` to `environment.json`, and set its database, runtime, source and library paths. Build the four pinned Jolt versions with the transactional build script. Run `python3 schedule.py matrix` on macOS. To reproduce the clock study, run `instrument.py` on a separate copy of each target’s `examples/jolt/full/query.cpp`, rebuild its diagnostic library, then run `python3 schedule.py attribution`. Results land next to the scripts. Run `python3 summarize.py OUTPUT_DIRECTORY` to recheck the EDN and reconstruct the tables. [Measurements, scripts and SHA-256 manifest](captures.tar.gz) · [Native build script](../../../../examples/jolt/parity/transactional-job/build.sh)
