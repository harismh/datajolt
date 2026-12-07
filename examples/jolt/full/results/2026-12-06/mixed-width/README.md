# Immutable IMDb JOB with mixed-width columns and bounded candidates

Both builds returned the frozen upstream JVM answer on every one of the 113 original queries in all three passes. The optimized build took **8.107 seconds** for a retained suite, down **19.9%** from 10.126 seconds. Whole-child peak resident memory fell **29.3%**. Seventy-five query means improved and 38 increased. [All per-query timings](timings.csv) · [Original actual rows](original.ednl) · [Optimized actual rows](optimized.ednl)

| Full May 2013 IMDb, 277,878,454 facts | First pass | Retained 1 | Retained 2 | Retained mean | Process wall | Peak RSS, bytes |
|---|---:|---:|---:|---:|---:|---:|
| Original `fdf50d78`, V1 | 14.643 s | 10.101 s | 10.151 s | 10.126 s | 35.667 s | 4,095,639,552 |
| Optimized `84982b35`, V2 | 11.615 s | 8.092 s | 8.121 s | 8.107 s | 28.578 s | 2,897,444,864 |

Fresh macOS arm64 Jolt v0.8.33 REPL processes ran serially on the 24 GiB M4 Pro. Each opened its own snapshot once and timed the same public `datalevin.core/q` calls in original registry order. Every result was checked and captured after its timer stopped. OS file caches were left as found. The timers, peak RSS and wall clock measure different things. RSS includes resident mapped pages and the JVM oracle ran separately. [Capture metadata and native library digests](capture.json) · [Original query provenance](../../../compare/jvm-README.md)

| Query | Original mean | Optimized mean |
|---|---:|---:|
| 20c | 326.71 ms | 24.72 ms |
| 26c | 311.51 ms | 33.30 ms |
| 20b | 253.29 ms | 27.97 ms |
| 17c | 198.55 ms | 84.42 ms |
| 31c | 204.71 ms | 182.08 ms |
| 17e | 257.27 ms | 258.41 ms |
| 17b | 226.33 ms | 260.85 ms |
| 8c | 109.20 ms | 138.51 ms |

A selected-query REPL trace on V1 explains two gains. In 26c and 20c, the expensive character-name predicate visited 32,537 and 32,570 IDs, down from 3,140,339 each. In 17c the cast group checked 12,500 rows to return 236, down from 36,244,344 checked. With the old reference-access header compiled into the same early planner, one retained selected run took 172/177/159/228 ms for 17c/26c/20c/31c, compared with 79/34/26/46 ms for the exact-enabled build. The complete workload has a different index-build history and its per-query results above are the primary benchmark. A scratch variant copied dense local domains into contiguous bitmaps on completion; it did not improve the selected 17e/8c checks and was discarded. An intermediate V1-only suite on the optimized access path before the final spill implementation took 8.253 seconds retained. These intermediate measurements do not isolate the disk format's contribution. [Earlier group traces](../../../compare/next-performance.md) · [Exact postings and cost limits](../../../exact-README.md)

## Snapshot and memory limits

The importer published 81 columns in 32.09 seconds from the original canonical fact stream, with peak RSS of 6,538,526,720 bytes including input and output mappings. The original 4,796,402,795-byte V1 store and new 3,528,468,521-byte V2 store differ by **1,267,934,274 bytes (26.4%)**. All 70 reference and string-offset columns fit in 32 bits here. The 11 signed-long columns kept 64 bits. The exact value-payload saving is 1,267,934,440 bytes, offset by an additional 166 bytes of catalog metadata. Other inputs select widths independently, with checked 64-bit fallback. Both layouts remain readable. [Format and boundary tests](../../../layout-README.md) · [164-file content manifest](snapshot.sha256)

Shared join domains keep small key lists and allocate bitmap pages only when used. Entity candidates use checked-width group-relative offsets. The measured revision used a default 32 MiB resident candidate **payload** threshold per group. Crossing it switches that group's stream to an unlinked scratch file. Filtering compacts bounded blocks in place and can move a small surviving set back into memory. A spilled cyclic group checks witnesses by streaming, without copying its entire candidate list into a sort or a witness index. At `84982b35`, the constrained runs could select a byte count and a spill directory. The current column executor fixes the group allowance at 1 MiB. [Current memory and reference-index policy](../../../README.md#candidate-memory)

The threshold covers candidate payloads per group. Vector growth can briefly keep the old and new allocations, and disk reads use up to 32 KiB per active block. Join-domain bitmaps, lookup tables for in-memory cyclic groups, snapshot indexes, concurrent work, OS page cache and temporary disk usage have separate costs. Cyclic streaming may trade considerable I/O and time for memory. Exact postings have a 32 MiB persistent sublimit inside the existing 256 MiB directory budget. These measurements use a host with enough RAM for the snapshot.

## Reproduce

Use the [bulk build and importer](../../../README.md) in two isolated checkouts at the listed revisions. Keep the V1 snapshot for the original binary. Import the same canonical stream and schema into a fresh directory with the optimized importer. From that V2 directory, `sha256sum -c /absolute/path/to/snapshot.sha256` verifies every published file. The manifest itself hashes to `08201cb9ca0080d907f7a0ab5500ea386ab37a8772d1ffae7a1d3c0da891ec52`.

Run each build in a fresh process from `examples/jolt` with its native library and a distinct output path. The capture driver from `84982b35` accepts both version headers and checks the full fact count.

```clojure
(load-file "full/compare/jolt-replay.clj")
(jolt-replay/capture! "/path/to/snapshot" "/path/to/replayed-queries.edn"
                      "full/results/2026-12-06/jvm-rows.edn" "/fresh/capture.ednl")
```

For the small checks run `python3 examples/jolt/full/test_bulk.py` and `python3 examples/jolt/full/test_layout.py` with Jolt and DLMDB configured. The former includes 21 public transaction-oracle cases, 20 reordered reference queries, a one-byte spill limit, scratch-error recovery, and C++ 32/64-bit offset and multi-block compaction boundary checks. A separate V2 REPL checked all 96 independent sparse graph cases under a 128-byte per-group threshold.
