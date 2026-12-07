# How Datalevin runs Datalog on Jolt

Datalevin lets an application describe the relationships it wants to find. Its query language, Datalog, shares its logic-programming roots with Prolog. The queries are written as Clojure data. The Jolt port keeps that interface and shares a parser with the original Datalevin on the Java Virtual Machine (JVM). For indexed snapshots, Jolt runs the Clojure front end on Chez Scheme and calls a handwritten C++ query executor. [Datalevin’s query language](../../../../README.md#use-as-a-datalog-store) · [Jolt’s language and runtime](https://jolt-lang.net/)

On the 113-query IMDb Join Order Benchmark (JOB), Jolt Datalevin `21f32f8d` ran in **4.949 seconds** and used a peak macOS physical footprint of **259.1 MiB** from the development checkout. PostgreSQL 18.6 took **31.40× as long** on the same Apple M4 Pro. JVM Datalevin `fc56446e` took **10.32× as long** and had **9.68× the peak physical footprint**. The same Jolt binary launched from a clean source export took **4.940 seconds** and used **235.4 MiB**. All 113 answers matched. [Measurements and query charts](../2026-12-07-job-fixed/README.md) · [The short version](five-seconds-on-imdb.md)

## Query architecture

![Both Datalevin implementations share the Datalog parser. JVM Datalevin plans joins over indexed facts. Jolt on Chez Scheme passes a plan to C++ to scan and join mapped columns from an indexed snapshot.](datalevin-query-architecture.svg)

The shared parser identifies the patterns, variables and constraints in a query. The JVM planner estimates the cost of alternative join orders and its operators read indexed facts. On Jolt’s indexed column path, the front end builds a plan and passes it, together with a handle to the open database snapshot, through a typed foreign-function interface (FFI). C++ reads columns mapped from the transactional store, chooses which inputs to visit as it learns which keys can match, and returns the result to Jolt. One execution call covers the scans and joins for each measured query. An ordinary write creates a new revision that uses Jolt’s general query evaluator. [JVM planning and execution](../../../../doc/query.md) · [Jolt plan and foreign call](../../../../src/datalevin/jolt/columns.jolt#L267) · [Transactional column reads](../../../../examples/jolt/parity/transactional-job/README.md)

Passing the surviving IDs from one join to the next gives later filters fewer rows to examine. Jolt keeps those IDs in compact sets. Each group keeps up to 1 MiB of candidate data in memory and spills larger sets to a temporary file. Reference indexes are built automatically. A new process can map them when it reopens the database. The result shape also matters. All 113 JOB queries ask for minima. When the join checks establish which rows have a complete match, the executor can take the smallest qualifying value directly. [Sol’s review of the two executors](jolt-jvm-design.md#database-design-factors-behind-the-engine-comparison)

A blind run changed the variable names and pattern order and withheld the expected answers. All 113 queries still matched the JVM. The audit also found that the runtime recognizes one nullable aggregate by its benchmark name, and that one upstream SQL translation can change an answer on incomplete data. [Architecture and benchmark audit](../2026-12-07-job-fixed/query-integrity.md)

## How the port came together

The times below identify commits in Japan Standard Time. Each before-and-after pair comes from its own experiment. The first full-data Jolt runs kept an immutable snapshot open. The later suite comparisons used fresh processes that reopened the transactional database. The final ratios compare complete implementations. [Commit history and measurement notes](jolt-jvm-design.md#port-milestones-in-commit-order)

### December 6, 2026

| Time | Milestone | What worked or improved |
|---|---|---|
| 08:02–09:40 | Shared parser and Datalog evaluation | The parser compiled at `50e4b87f`. At `303930b6` it read all 113 forms, with zero executing unchanged. Support for `min` at `0f134068` made the first 15 run. At `03dc0b69` all 113 worked on transactional test data. [REPL history](history-repl.json) · [Fixture checks](../../../../examples/jolt/test/job.clj) |
| 09:43–09:51 | First C++ column executor, `b6404cad` | At `9bef30a2` all 113 answers matched on the full IMDb data. With the databases held open, Jolt took **27.83 s** and JVM `fc56446e` took **27.58 s**. The two implementations started close together. [First full-data timings](../../../../examples/jolt/full/results/2026-12-06/timings.csv) |
| 10:19–12:36 | Reuse known join keys, then store narrower values | On the same immutable layout, selective joins and reference lookups cut **27.77 s to 9.97 s** (`f18aec83` to `fdf50d78`). In a separate paired run, narrower columns, reference access and compact candidates together cut **10.13 s to 8.11 s** at `84982b35`. [Selective joins](../../../../examples/jolt/full/README.md#selective-immutable-joins) · [Storage and access measurements](../../../../examples/jolt/full/results/2026-12-06/mixed-width/README.md) |
| 16:26–20:53 | Run on a reopened transactional database | At `2817ff92` a new process opened the database built by the original 21 table loads and matched every answer. On this indexed revision Jolt `e3d9cc19` took **11.38 s** and JVM `fc56446e` took **49.10 s** in the December 6 comparison. [Reopen check](../../../../examples/jolt/parity/transactional-job/original-verified.edn) · [Four-engine study](README.md) |

### December 7, 2026

| Time | Milestone | What worked or improved |
|---|---|---|
| 09:48–11:13 | Cut repeated work in scans and joins | Testing packed reference IDs directly and revisiting only affected joins cut **11.25 s to 8.90 s** at `f803c0fa`. The planner then delayed expensive filters until other inputs had narrowed the rows. A later pair of changes stopped rechecking known keys and cut **7.923 s to 7.014 s** (`84fa1e5d` to `deeedae5`). [Scan and join work](../2026-12-07-query-performance/README.md) · [Join ordering](../2026-12-07-job-followup/README.md#what-changed) · [Paired operator measurements](../2026-12-07-job-operators/README.md#jolt-changes) |
| 13:35–13:53 | Reuse reference indexes after reopen | Mapping prepared indexes cut peak memory from **440.8 to 274.0 MiB** (`b685f6d7` to `8fa4cd79`). That change alone took slightly longer. Combined with more selective join ordering at `20dff38b`, the result was **7.032 s and 274.2 MiB**. [Separate and combined measurements](../2026-12-07-job-joins-mapped/README.md#changes-measured-separately-and-together) |
| 14:40–16:20 | Skip ranges, batch temporary writes and filter in blocks | Reusing saved key ranges and checking membership earlier cut **6.856 s to 6.346 s** at `b4480dfc`. With only 1 MiB per group, batching writes to temporary files cut **7.045 s to 6.662 s** at `c62eeddd`. A bounded bitmap for scan workers then cut **6.403 s to 5.748 s** at 32 MiB (`885f1481` to `4f64432b`). [Range scans](../2026-12-07-job-range-scans/README.md#component-measurements) · [Temporary writes](../2026-12-07-jolt-spill/README.md) · [Worker filters](../2026-12-07-job-scan-experiments/README.md) |
| 16:44–16:58 | Batch reference checks and verify only the index pages a lookup touches | Testing up to 64 rows together cut **5.851 s to 4.770 s** (`4f64432b` to `f5a350ed`). Adding page-level verification gave **4.535 s** at `93ef1a83` in that study. The reference-only run at `4fce7e4c` reached **34.02×** the PostgreSQL query speed with a 32 MiB allowance. A 4 MiB experiment with value-ordered indexes reached the three historical ratios together, **33.85×** PostgreSQL speed, **11.13×** JVM speed and **10.06×** the JVM memory ratio. [Isolated and combined experiments](../2026-12-07-job-batched-ordered/README.md#what-each-sol-experiment-changed) |
| 19:40 | Fix the memory policy and retire ordered indexes | At `21f32f8d`, each candidate group uses 1 MiB and a reopened database automatically maps the reference files it needs. This removed an index preparation step that had taken **5.976 s** and written **695.3 MiB** on IMDb. [Runtime guide](../../../../examples/jolt/full/README.md#candidate-memory) · [Reopen measurements](../2026-12-07-job-fixed/README.md) |

The December 7 executor changes all used Jolt v0.8.33. At `f803c0fa`, **99.11%** of warm public query time elapsed inside C++. When Jolt and Java called the same C++ binary with the same 113 prepared plans, Java finished **23 ms** sooner overall. Jolt’s **9.51×** native-region result came from a separate filter loop on data already in memory. [Matched host calls](../2026-12-07-query-performance/compiler/host-ffi/README.md) · [Matched compiler experiment](../2026-12-07-query-performance/compiler/README.md)

### The final comparison

On December 7, `f2fb7ae8` recorded the JVM and SQL runs. We compared those same measurements with fresh runs of Jolt `21f32f8d`. The first pass built 182.6 MiB of reference files. The next process reused every file. All eight timed checkout runs and all four clean-export runs matched the JVM on every query. [Reopen evidence and measurements](../2026-12-07-job-fixed/README.md)

| Engine | Suite time | Peak macOS physical footprint |
|---|---:|---:|
| Jolt Datalevin `21f32f8d`, checkout | **4.949 s** | **259.1 MiB** |
| Jolt Datalevin `21f32f8d`, clean source export | **4.940 s** | **235.4 MiB** |
| JVM Datalevin `fc56446e` | 51.068 s | 2,508.0 MiB |
| PostgreSQL 18.6 | 155.390 s | 998.8 MiB |
| SQLite 3.51.1 | ≥818.527 s | 117.0 MiB |

The earlier experiments at `4fce7e4c` guided the storage choice. One MiB per group with reference indexes alone had the lowest median peak memory. On the later clean source export, the JVM used **10.65×** the Jolt footprint. From the checkout it used **9.68×**. Both series used the same policy and binary. The reason for the footprint difference remains open. [Recorded memory sweep](../2026-12-07-job-batched-ordered/README.md#time-and-memory-on-the-release) · [Fresh process observations](../2026-12-07-job-fixed/processes.csv)

The JVM result is the median of four fresh processes. PostgreSQL and SQLite each had a measured pass after warmup. SQLite had nine 60-second timeouts and 95 answers matching the JVM under its default `LIKE`. [Four-engine chart](../2026-12-07-job-fixed/job-family-latency.svg) · [Per-query results](../2026-12-07-job-fixed/per-query.csv)
