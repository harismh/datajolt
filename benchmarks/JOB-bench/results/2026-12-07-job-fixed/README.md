# IMDb JOB with automatic reference indexes

Jolt Datalevin `21f32f8d` ran all 113 queries in **4.949 s** with a **259.1 MiB** peak physical footprint across eight fresh REPLs launched from the checkout. JVM Datalevin `fc56446e` took **10.32× as long** and had **9.68× the peak macOS physical footprint**. PostgreSQL 18.6 took **31.40× as long**. The JVM, PostgreSQL and SQLite measurements are the saved December 7 runs on the same Apple M4 Pro. [Jolt process measurements](processes.csv) · [JVM and SQL measurements](../2026-12-07-job-batched-ordered/control-processes.csv)

| Engine and source | Fresh measured processes | Median suite time | Median peak footprint | Answers matching JVM |
|---|---:|---:|---:|---:|
| Jolt `21f32f8d`, checkout | 8 | 4.949 s | 259.1 MiB | 113/113 |
| Jolt `21f32f8d`, clean source export | 4 | 4.940 s | 235.4 MiB | 113/113 |
| Jolt `4fce7e4c`, clean source export, 1 MiB with reference indexes | 4 | 4.976 s | 237.2 MiB | 113/113 |
| JVM Datalevin `fc56446e` | 4 | 51.068 s | 2,508.0 MiB | 113/113 |
| PostgreSQL 18.6 | 1 | 155.390 s | 998.8 MiB | 113/113 |
| SQLite 3.51.1 | 1 | ≥818.527 s | 117.0 MiB | 95/113 |

![IMDb JOB latency by family. Orange is Jolt, green is JVM Datalevin, and the dashed line is SQLite’s 60-second per-query cutoff.](job-family-latency.svg)

Each Jolt bar sums the per-query medians from the eight checkout runs. The suite table takes the median of complete process totals. SQLite finished 104 queries. Nine answers differed under its default `LIKE`, and nine queries reached the 60 s cutoff. [All 113 queries](job-query-latency.svg) · [Plotted values](per-query.csv) · [SQL result checks](../2026-12-07-job-batched-ordered/README.md#four-engines-on-december-7)

Jolt was faster on **107/113** individual query medians. Peak RSS was **2,806.2 MiB** for Jolt and **7,274.7 MiB** for the JVM, a **2.59×** ratio. The independent audit verified the figures from the raw samples and checked for benchmark-specific execution and SQL translation differences. [Integrity checks and limitations](query-integrity.md) · [Short article](../2026-12-06-four-engines/five-seconds-on-imdb.md)

## What changed on reopen

Every candidate group has a 1 MiB payload allowance. A large group can spill to a temporary file. The executor automatically builds reference-to-row indexes and per-block key ranges for the columns a query uses. For this database the first public pass created six posting files and 17 range summaries totaling **191,468,440 bytes (182.6 MiB)**. After close and reopen the next process mapped all 23 files. Their contents and modification times stayed the same through the eight timed checkout runs. The retired ordered-index experiment had required an additional **695.3 MiB** and **5.976 s** of preparation. [Index inventory and reopen traces](captures.tar.gz) · [Earlier index costs](../2026-12-07-job-batched-ordered/README.md#time-and-memory-on-the-release)

The checkout's median peak footprint was higher than the earlier 235.4 MiB published at `4fce7e4c`. To check the code change, we repeated both commits from clean source exports on the same database copy in four alternating pairs. The earlier commit measured **237.2 MiB** and the current one **235.4 MiB**. All four current-export runs met both 10× thresholds against the saved JVM medians. All eight checkout runs met the time threshold and exceeded the 250.8 MiB memory threshold. The launch series establish the range we observed. They leave the cause of the footprint difference open. [All 16 process observations](processes.csv)

## Measurement and reproduction

The first pass started with an empty index directory on a copy of the 277,878,454-datom IMDb database at revision 21. Each measured process reopened that revision and ran the 113 original public `d/q` forms once in their saved registry order. The suite time sums the intervals from entering each query through realizing its results. Database open and answer verification fall outside the query timers. macOS physical footprint was sampled every 100 ms over the Jolt engine process tree from startup through exit. Peak resident memory is recorded separately. [Source revisions, database digest and medians](summary.json)

The build used Jolt v0.8.33 and the native transactional library from `21f32f8d`. The same native binary served both current-source series. Each captured result was compared with the saved JVM rows in the REPL and verified again from disk. This covered **2,034 JOB answers** across first use, traced reopen and 16 measured processes. Independently enumerated joins on three generated graphs also matched on 225 query variants, both before and after reopen. [Raw JOB captures, verifier and measurement scripts](captures.tar.gz) · [Independent join oracle](../2026-12-07-job-batched-ordered/captures.tar.gz)

To replay a current run on macOS, build the transactional library, prepare the same revision of IMDb, and extract the capture archive into a new directory. Run the command below from that directory with absolute paths to the Jolt project, copied database and libraries. The first process builds the reference files. Repeat with a new output directory to time a fresh process reopening them. The checkout and source-export series use the same command. [Transactional loader and build instructions](../../../../examples/jolt/parity/transactional-job/README.md)

```sh
python3 measure.py jolt fresh run-1 \
  --commit 21f32f8d974f17fcc25e53ea55c1ea4c2512a564 \
  --project "$JOLT_PROJECT" --store "$JOB_STORE" \
  --jolt "$JOLT" --native "$COLUMNS_LIBRARY" --dlmdb "$DLMDB_LIBRARY"
bb verify-answers.clj replayed-queries.edn replayed-jvm.edn run-1/fresh.ednl
```

Regenerate both charts from the committed per-query table with `python3 ../2026-12-07-job-batched-ordered/render-job.py .` in this results directory. [Chart source](../2026-12-07-job-batched-ordered/render-job.py)
