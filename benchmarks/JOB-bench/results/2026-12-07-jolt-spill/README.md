# IMDb JOB with bounded spill writes

Jolt `61940806` completed all 113 original queries in **6.473 s** at the default 32 MiB per-group candidate budget, with **272.6 MiB** of peak charged memory. The saved JVM run at `fc56446e` took **49.081 s** and used **2,446.0 MiB**. Jolt delivered **7.58×** the JVM query speed. The JVM used **8.97×** as much charged memory. At 1 MiB, this Jolt revision took **6.705 s** and used **232.8 MiB**. [Process measurements](summary.json) · [Per-query medians](per-query.csv)

![All 113 query latencies, with Jolt in orange and the JVM in green.](job-query-latency.svg)

## Effect of batching

The paired experiment changed only candidate spill handling. Four fresh-process rounds per cell used a balanced order on the same reopened 277,878,454-datom revision and the same prepared index files. Each cell also ran one warmup and two measured passes on a single live REPL handle. Query clocks exclude process startup and store opening. Memory is the median of sampled peak macOS physical footprint, which differs from RSS when file-backed pages are mapped. Other benchmark jobs shared the 24 GiB M4 Pro. [Full timing series, order and peaks](summary.json) · [REPL records and replay scripts](captures.tar.gz)

| Per-group budget | Jolt `b4480dfc` | Jolt `c62eeddd` | Time on retained handle, before → after | Peak charged memory, before → after |
|---|---:|---:|---:|---:|
| 32 MiB | 6.467 s | 6.488 s | 5.547 → 5.564 s | 277.9 → 274.2 MiB |
| 1 MiB | 7.045 s | 6.662 s | 6.328 → 5.721 s | 235.5 → 237.1 MiB |

At 1 MiB, 43 queries spilled into 57 files at both revisions. Batching cut C `fwrite` calls from **20,420,965 to 6,669**, while completed writes went from 150.84 to 150.65 MB. The pending tail can satisfy reads in memory. Reads fell from 317.94 to 316.28 MB. These are counts at the C stdio boundary. At this budget all four paired rounds improved, with **5.4%** less median query time. At the default budget no query created a spill file, and the two medians were within **0.3%**. [Per-cap I/O](stdio.json) · [Implementation](../../../../examples/jolt/full/candidate_rows.hpp)

## Checks beyond IMDb

On a separate telemetry schema, both revisions returned all 2,160 expected answers across 36 fresh processes, two ID layouts and budgets of 4 KiB, 1 MiB and 32 MiB. At 4 KiB, time for 30 queries fell from 95.4 to 71.9 ms on narrow IDs and from 139.7 to 113.9 ms on wide IDs (medians of three first passes each). At 1 MiB and 32 MiB the differences stayed within 2 ms on these first passes. Native tests also cover random access around the pending tail, compaction, regrowth, scratch failure, cleanup and 1-byte budgets. [Telemetry measurements](telemetry.json) · [Repeated native measurements by SHA](native-spill.csv)

The public harness checked 3,164 answers in the isolated spill comparison, 452 in instrumented builds, 904 in the first integrated runs and 1,808 in the final comparison between `c62eeddd` and `61940806`. Every returned relation matched the original JVM oracle. The integrated headline and chart retain all eight fresh timings per cap. The first default-cap pass overlapped the SF1 and IDoc runs and took 15.36 s. The median of that first series was 6.960 s. The four subsequent balanced rounds at the same cap had medians of 6.424 s at `c62eeddd` and 6.424 s at `61940806`. The Mach-O code-section digests of the two native JOB libraries match. [Run order and individual timings](summary.json)

The chart retains the earlier PostgreSQL 18.6 and SQLite 3.51.1 runs. Hatching marks SQLite’s 60 s cutoffs and open circles mark completed queries with different answers. [All 33 families](job-family-latency.svg) · [Saved controls and protocol](../2026-12-07-job-range-scans/README.md)
