# IMDb JOB with bounded parallel scans

Jolt `4f64432b` answered all 113 original IMDb JOB queries in **5.748 s** at the default budget, **8.54× as fast** as JVM `fc56446e` at 49.081 s. Median peak charged memory was **282.4 MiB** versus **2,446.0 MiB**. At 1 MiB per candidate group, Jolt took **6.458 s** and used **237.4 MiB**. The 10× query-time target is 4.908 s, leaving **0.840 s** to save at the default settings. [Source-pinned process measurements](summary.json) · [Per-query medians](per-query.csv)

| Per-group budget | Jolt `885f1481` | Jolt `4f64432b` | JVM time / Jolt time | Jolt peak footprint | JVM footprint / Jolt footprint |
|---|---:|---:|---:|---:|---:|
| 32 MiB | 6.403 s | **5.748 s** | **8.54×** | 282.4 MiB | 8.66× |
| 1 MiB | 6.512 s | **6.458 s** | **7.60×** | 237.4 MiB | 10.30× |

In the integrated comparison, median elapsed time changed by -10.2% at 32 MiB and -0.8% at 1 MiB. It won 4/4 and 3/4 paired full-suite elapsed times. At the default setting the medians improved in 29/33 families and 89/113 individual queries. The saved JVM controls and query inputs are identical to the [previous comparison](../2026-12-07-jolt-spill/README.md).

![Times for all 113 original IMDb queries, with JVM Datalevin in green and Jolt Datalevin in orange.](job-query-latency.svg)

## Three experiments

| Experiment | Isolated Jolt commit | 32 MiB time | Peak footprint | 1 MiB time | Peak footprint | Paired time wins at 32, 1 MiB |
|---|---|---:|---:|---:|---:|---:|
| Common starting revision | `c07a4f18` | 6.366 s | 274.3 MiB | 6.512 s | 232.6 MiB | — |
| JOLT-122 · Fuse one downstream key | `e443d352` | 6.658 s | 273.6 MiB | 6.785 s | 232.7 MiB | 1/4, 0/4 |
| JOLT-123 · Choose per-tile access | `44863f27` | 6.326 s | 276.3 MiB | 6.463 s | 235.8 MiB | 4/4, 4/4 |
| JOLT-124 · Queue worker row IDs | `684c3059` | 6.210 s | 307.7 MiB | 6.560 s | 232.8 MiB | 4/4, 1/4 |
| JOLT-124 · Encode worker matches as bits | `d289bb9f` | 5.741 s | 276.3 MiB | 6.497 s | 233.2 MiB | 4/4, 2/4 |
| JOLT-124 · Estimate spills before splitting | `32689069` | 5.987 s | 277.7 MiB | 6.806 s | 238.0 MiB | 4/4, 0/4 |

JOLT-122 moved one unbound reference projection into the producer loop. All first-pass projections with exactly one new direct field took 197–198 ms across the 113 retained queries. The separate group scans took 4.66–4.67 s. The fused implementation added work to the hot loop and lost time in the complete runs. JOLT-123 compared real posting-bucket lengths with the zone-surviving scan span inside each tile. Both access paths executed on the held-out layouts. The tile chooser won all eight coordinator JOB pairs by under 1% in the median at each cap. The earlier runs and the separately generated dense and skewed layouts gave mixed results. Both prototypes remain available by commit. [Native clocks](operator-clocks.json) · [All isolated runs](experiments.csv)

JOLT-124 evaluates eligible packed ranges of at least 1,048,576 rows in two halves. The worker reads immutable columns and writes matching positions to a bounded bitmap. The caller owns the LMDB transaction, checks the first half and emits survivors in the original range order. The executor debits the mask from the group’s candidate budget, falls back on small ranges and wide masks, and replays the second half serially if its worker encounters a predicate exception. [Executor](../../../../examples/jolt/full/query.cpp) · [Order, error and budget fixture](../../../../examples/jolt/full/test_job_parallel_scan.cpp)

The retained implementation uses the bitmap directly. The alternative integrated revision `ba78ffa5` took 5.745 s at 32 MiB and 6.599 s at 1 MiB in the same series. A specially constructed 257,405-row selection fits in 1 MiB before reserving its 71,680-byte mask. The simple bitmap spilled in eight executions. Estimating headroom kept all eight in memory, with additional sampling work. The earlier row-ID queue reached 307.7 MiB of charged memory at the default settings. [Independent experiments and raw REPLs](captures.tar.gz)

## Independent data and boundaries

Six independently generated station, reading and depot layouts tested sparse and dense selections, local skew, a missing key, permutations and multiplicities after closing and reopening the database. Each layout and budget ran the three sources in A/B/C/C/B/A order. All 2,880 timed and multiplicity answers matched the Python oracle. The table gives medians of each process’s eight dense-query clocks. Positive changes mean longer elapsed time. [All counts and timings](heldout.json) · [REPL probes](probes/README.md)

| Layout, rows | Budget | Jolt `885f1481` | Jolt `4f64432b` | Time change |
|---|---:|---:|---:|---:|
| 1,048,563, below the worker threshold | 0.25 MiB | 114.0 ms | 119.3 ms | +4.7% |
| 1,048,563, below the worker threshold | 4 MiB | 106.1 ms | 114.3 ms | +7.7% |
| 2,274,099, independent seed | 0.25 MiB | 245.8 ms | 256.1 ms | +4.2% |
| 2,274,099, independent seed | 4 MiB | 230.1 ms | 198.8 ms | -13.6% |
| 1,146,880, narrow | 1 MiB | 122.6 ms | 117.2 ms | -4.4% |
| 1,146,880, narrow | 32 MiB | 117.6 ms | 115.8 ms | -1.6% |
| 3,145,728, narrow | 1 MiB | 348.0 ms | 312.4 ms | -10.2% |
| 3,145,728, narrow | 32 MiB | 316.0 ms | 288.0 ms | -8.9% |
| 1,183,744, wide references | 1 MiB | 203.4 ms | 202.6 ms | -0.4% |
| 1,183,744, wide references | 32 MiB | 194.8 ms | 208.5 ms | +7.0% |
| 1,146,880, near the spill boundary | 1 MiB | 82.8 ms | 77.1 ms | -6.9% |
| 1,146,880, near the spill boundary | 32 MiB | 82.4 ms | 75.9 ms | -7.9% |

On the independent 3,145,728-row layout, dense-query time fell 10.2% at 1 MiB and 8.9% at 32 MiB. At 2,274,099 rows it fell 13.6% with 4 MiB. Some layouts that took the serial fallback regressed. The 1,048,563-row case took 7.7% longer on dense queries at 4 MiB. The wide-reference case took 7.0% longer on dense queries and 17.6% longer across all its forms at 32 MiB. The corpus includes a historical transactional snapshot read across a concurrent writer and a fresh reader observing its update. A predicate failing on either half leaves the next public query usable. [Historical snapshot](probes/history.clj) · [Predicate error recovery](probes/errors.clj)

## Measurement

The library for each revision was compiled from a verified Git export with the production flags. The 113 original forms used a reopened revision 21 database containing 277,878,454 datoms and the same 23 prepared index files. Each timed query used public `d/q`. The timers exclude startup and database opening. Peak memory is macOS physical footprint sampled for the runtime process tree. RSS is recorded separately. The two values account for file-backed pages differently. Every query’s result was compared to the saved JVM rows. The isolated trials and the final comparisons verified **9,040** answers. The final 32 MiB timings were 5.757, 5.683, 5.791, 5.739 s. The raw series retains the first `c07a4f18` default-budget process, which took 13.776 s, alongside its three subsequent runs. The reported medians use all four. [Per-process times, memory and order](summary.json) · [Replay artifacts](captures.tar.gz)

The chart reuses the original saved PostgreSQL 18.6, SQLite 3.51.1 and JVM runs. SQLite timeouts appear at 60 s and differing completed answers have an open marker. [All 33 families](job-family-latency.svg) · [Original engine comparisons](../2026-12-07-job-range-scans/README.md)
