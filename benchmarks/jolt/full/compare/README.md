# All 113 IMDb JOB queries on immutable Jolt and upstream JVM Datalevin

All **678 full-data observations** matched the independent oracle. Both engines returned the same projected values for each of the 113 original query forms in all three passes. Five queries returned zero rows on every pass: 2c, 5a, 5b, 10b and 32a. The other 108 each returned one aggregate row. [All 113 actual results and timings](all-queries.md) · [CSV with separate Jolt and JVM values](comparison.csv)

| Full IMDb, 277,878,454 facts | First pass | Retained 1 | Retained 2 | Retained mean | Queries faster |
|---|---:|---:|---:|---:|---:|
| Jolt v0.8.33 on immutable columns | 16.479 s | 10.025 s | 9.999 s | **10.012 s** | **93** |
| Upstream JVM Datalevin on DLMDB | 37.434 s | 32.851 s | 33.234 s | **33.043 s** | **20** |

The JVM took **3.30× as long** as immutable Jolt across these 113 queries. The JVM was faster on 2c, 3b, 4a, 6e, 8b, 8c, 13c, 16d, 17c, 17e, 22b, 24b, 25b, 26a, 26c, 30a, 31a, 31b, 31c and 32b. The individual retained-pass winners differed for 1d, 4b, 6e, 19b, 25c, 31a and 31b.

A separate three-pass JVM control before the successful live probe totaled 43.162, 41.314 and 39.766 seconds (40.540 seconds retained mean). An earlier independent replay of the same revisions on this host measured retained means of 9.975 seconds for Jolt and 32.533 seconds for the JVM. The primary table and chart use the fresh post-probe series. Each series contains two retained observations per query.

![Per-query retained means on logarithmic axes, with an equal-time diagonal](jolt-jvm.svg)

### Largest absolute retained-time gaps

| Query | Faster | Jolt mean | JVM mean | Gap |
|---|---|---:|---:|---:|
| 16b | Jolt | 222.07 ms | 2,190.99 ms | 1,968.92 ms |
| 6f | Jolt | 225.59 ms | 1,888.09 ms | 1,662.50 ms |
| 20a | Jolt | 257.02 ms | 1,749.55 ms | 1,492.54 ms |
| 7c | Jolt | 167.87 ms | 1,602.73 ms | 1,434.86 ms |
| 13a | Jolt | 66.46 ms | 1,336.04 ms | 1,269.58 ms |
| 26c | JVM | 311.67 ms | 56.63 ms | 255.03 ms |
| 17e | JVM | 253.28 ms | 3.81 ms | 249.47 ms |
| 17c | JVM | 197.24 ms | 26.45 ms | 170.79 ms |
| 31c | JVM | 196.96 ms | 80.75 ms | 116.20 ms |
| 8c | JVM | 105.89 ms | 8.53 ms | 97.36 ms |

[Follow-up latency and memory measurements and recommended experiments](next-performance.md)

### What ran

Sol ran the full-data Jolt capture first and released the host to Luna for the JVM capture. Both used public `datalevin.core/q` over the original ordered registry of [upstream query definitions](https://github.com/datalevin/datalevin/blob/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/JOB-bench/src/datalevin_bench/core.clj). The Jolt source revision was `fdf50d78`, on macOS arm64, with its Jolt parser/lowering and C++ immutable column operators. JVM Datalevin used `fc56446e`, Clojure 1.12.6 and its original DLMDB-backed database. Each engine kept one database handle across its measured passes. OS file caches were left as found.

The timers surround each public query and result realization. The JVM capture uses the established `(vec (d/q ...))` timing boundary. Jolt decodes the result before `d/q` returns. Capture output and oracle comparison are outside both timers. The JVM disables the query-result cache, clears its plan cache before every query, and sets reservoir sampling seeds to 397, 397 and 396. Jolt has no result cache and reuses snapshot-owned reference indexes after first use. The first pass is recorded separately. Each reported winner compares the arithmetic means of the two retained observations. [Jolt capture and replay](jolt-README.md) · [JVM capture and replay](jvm-README.md)

### Scoped transactional Jolt on the shared fixture

On the separate **74-entity, 165-datom fixture**, all 113 originals agreed on four paths: upstream JVM, ordinary transactional Jolt, scoped transactional Jolt using `d/with-db`, and immutable Jolt. Each path returned 26 nonempty and 87 empty relations. For query 1a all four returned `(["(co-production)" "Zulu" 2012])`. The fixture includes joins, missing values, multiple projections and Unicode. The immutable fixture was imported from every datom read from the reopened JVM fixture. Ordinary and scoped Jolt ran in separately reopened transactional connections. [All four actual results for each fixture query](fixture-rows.ednl) · [Fixture definitions](../../../../test/jolt/job.clj)

The available full-dataset Jolt store is the immutable column snapshot. A read-only lookup of the main-DB `datalevin/jolt/header` key found no compatible full transactional Jolt database among the five large JOB DLMDB files in the benchmark workspaces. This included three 16,157,523,968-byte JVM files and the projected and native SBCL files. The same lookup found the key in a known Jolt transactional store. The current transactional port sets a 256 MiB map size. Full-data scoped timings would require a compatible full transaction-store loading path. [Jolt format header](../../../../src/datalevin/core.jolt) · [DLMDB map setup](../../../../src/datalevin/jolt/lmdb.jolt)

### Reproduce the comparisons

Run the Jolt and JVM capture procedures serially. To regenerate the table from those measured files and the frozen independently generated oracle, create an empty output directory and run from `benchmarks/jolt`:

```sh
jolt run full/compare/join.clj full/compare/jolt-rows.ednl full/compare/jvm-rows.ednl \
  full/results/2026-12-06/jvm-rows.edn "$OUTPUT"
```

The join rejects incorrect engine metadata, duplicate or missing observations, unexpected seeds and differing rows. It preserves the distinct printed collection forms in the CSV and compares their EDN values structurally. For the separate fixture set `JOLT` and `DATALEVIN_DLMDB_LIBRARY` as in the embedded guide. The JVM checkout must be pinned at `fc56446e` with compiled Java classes. The command builds the small bulk tools under a temporary directory, creates fresh stores, runs both runtimes and writes actual results to a new file.

```sh
python3 full/compare/fixture.py "$OUTPUT/fixture-rows.ednl" --jvm-root "$UPSTREAM"
```
