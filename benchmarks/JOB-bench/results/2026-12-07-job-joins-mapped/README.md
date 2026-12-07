# IMDb JOB with join ordering and mapped reference indexes

Jolt Datalevin `20dff38b` returned all **113 original answers** in a fresh-process median of **7.032 s**. The archived original JVM Datalevin `fc56446e` took **49.081 s**, a **6.98×** speed ratio. Median peak physical footprint was **274.2 MiB** for Jolt and **2,446.0 MiB** for the JVM, **8.92×** as much on the JVM. This run measured only Jolt. [Verified suite totals](summary.json) · [All 113 queries](per-query.csv)

With a 1 MiB candidate limit, the same Jolt commit used **236.2 MiB** peak charged memory and took **7.388 s**, giving **6.64×** the JVM query speed while using **1/10.36** of its charged memory. [Budget measurements](memory-budget.json)

![Progress toward the time and memory targets for each measured Jolt commit.](job-targets.svg)

## The 10× targets

| Metric | Archived JVM | Jolt | One-tenth of JVM | Jolt distance to target |
|---|---:|---:|---:|---:|
| Fresh query time | 49.081 s | 7.032 s | 4.908 s | 2.124 s above |
| Peak charged memory | 2,446.0 MiB | 274.2 MiB | 244.6 MiB | 29.6 MiB above |
| Peak RSS | 7.347 GiB | 2.827 GiB | 0.735 GiB | 2.092 GiB above |

On per-query medians, Jolt was faster on **102/113** compared with JVM `fc56446e`. The speed target applies to the suite total. Physical footprint counts memory charged to the process by macOS. RSS includes resident file-backed database and index pages. [Measurements by commit](summary.json)

## Changes measured separately and together

| Jolt change | Commit | Fresh median | Fresh range | Open database, two-pass mean | Peak charged | Peak RSS |
|---|---|---:|---:|---:|---:|---:|
| Previous Jolt | `b685f6d7` | 7.069 s | 7.044–7.088 s | 5.936 s | 440.8 MiB | 2.809 GiB |
| Join ordering | `c9b3b37d` | 6.838 s | 6.789–6.942 s | 5.716 s | 440.8 MiB | 2.814 GiB |
| Mapped reference indexes | `8fa4cd79` | 7.303 s | 7.124–7.611 s | 5.965 s | 274.0 MiB | 2.822 GiB |
| Both changes | `20dff38b` | 7.032 s | 6.880–7.236 s | 5.688 s | 274.2 MiB | 2.827 GiB |

Compared with `b685f6d7` in this experiment, `20dff38b` took **0.5% less time** and finished faster in **5/8** paired rounds. The median of the paired suite changes was -0.031 s. The earlier published median of 7.003 s at `b685f6d7` came from four different fresh processes. [Previous run](../2026-12-07-job-operators/README.md) · [Individual observations and page faults](summary.json)

![Individual fresh-process times by Jolt commit.](job-jolt-changes.svg)

At `b0559e45`, Sol changed the order in which the executor visits entity groups. A large group with a string literal can wait when a bounded sample predicts that an already constrained neighbor will supply a small set of entity IDs. Only mandatory, direct string-membership predicates qualify for this sample. In the recorded traces, casting ran before the name lookup. Name visits fell from 2,701,134 to 12,574 on `18c`, 1,702 on `25a` and 4,917 on `25c`. Cast still traversed the same slots in those queries. Two attempts to move a broad movie-info scan behind another group failed to improve the original-order run. Those attempts stayed out of the measured build.

At `c9b3b37d` the executor can also choose a different reference within one scan. It samples up to 512 positions and switches only when exact postings can supply the rows. The experiment reduced the initial candidates in `10a` and `10b` from 12,670,962 role-range visits each to 78,030 and 17,218 movie postings. The fresh-process tradeoff was visible in `19a`, which became the first query to build the role range summaries. A separate work budget for speculative reads preserved the existing posting path on `30a` while sharing the same memory ceiling. [Planner and executor](../../../../examples/jolt/full/query.cpp) · [Reference access](../../../../examples/jolt/full/ref_access.hpp) · [Worker traces](captures.tar.gz)

At `6e1281b9`, Luna made reference-to-row directories reusable on reopen. Each index identifies its source column, database file, logical revision, and native read transaction. The executor atomically publishes a completed file and verifies checksums when it first uses a mapped tile. Readers retain their own mapping. A missing or unusable index can use the ordinary scan or in-memory directory. The persistent index directory is opt-in through `DATALEVIN_JOLT_REF_INDEX_DIR`. A separate correction at `8fa4cd79` makes an unidentified borrowed source use a private index. A regression opens two different sources with the same column name and checks each result. At `20dff38b`, both changes run through the same public query entry point on Jolt v0.8.33. The compared builds use identical C++ compiler flags. [Reference-index implementation](../../../../examples/jolt/full/ref_access.hpp) · [Transactional entry point](../../../../src/datalevin/jolt/transactional_columns.jolt) · [Index preparation](../../../../examples/jolt/full/README.md#optional-persistent-reference-directories)

## Index preparation and memory

Each commit started with a separate empty index directory. The first pass performs all 113 queries and builds the selected indexes lazily. A second process ran the same forms after reopening the database. These are single observations at the default candidate budget. The repeated fresh-process runs use these prepared indexes and retain the per-query cost of reopening and checking their pages.

| Jolt commit | Empty directory, query time | Empty directory, charged peak | First reopen, query time | First reopen, charged peak | Index files | Disk size |
|---|---:|---:|---:|---:|---:|---:|
| `8fa4cd79` | 7.247 s | 443.3 MiB | 7.188 s | 277.7 MiB | 6 | 179.22 MiB |
| `20dff38b` | 7.027 s | 440.1 MiB | 6.916 s | 277.1 MiB | 6 | 179.22 MiB |

The files retained the same names, sizes, inodes, modification times and SHA-256 hashes across reopen. An independent live REPL check used `lsof` while the database read transaction was still open and saw every prepared file. All 113 answers matched the archived JVM in each preparation and observation pass. A new database revision gets a distinct index identity. Older index files occupy disk until removed. [File inventories](summary.json) · [Preparation instructions](../../../../examples/jolt/full/README.md#optional-persistent-reference-directories)

## Candidate-memory budgets on the combined commit

We remeasured the same `20dff38b` executable and indexes with two per-group candidate limits. Each configuration had four fresh processes in alternating order, plus a separate three-pass REPL. At the lower limit, large candidate lists spill to private temporary files on APFS. Their read/write time is included.

| Candidate limit per group | Fresh median | JVM time / Jolt | Open database mean | Peak charged | JVM charged / Jolt | Peak RSS |
|---|---:|---:|---:|---:|---:|---:|
| 32 MiB | 6.876 s | 7.14× | 5.685 s | 277.3 MiB | 8.82× | 2.830 GiB |
| 1 MiB | 7.388 s | 6.64× | 6.328 s | 236.2 MiB | 10.36× | 2.790 GiB |

Within this budget comparison, reducing the limit saved 41.1 MiB of peak charged memory and added 0.512 s (7.4%) to the fresh suite median.

The 1 MiB configuration was **8.4 MiB below** the one-tenth JVM footprint and **2.480 s above** the time target. All **1,582 answers** in this additional experiment matched the JVM oracle. [Budget measurements](memory-budget.json) · [Per-query budget comparison](memory-budget-per-query.csv)

Across the four fresh 1 MiB runs, sampled charged memory ranged from 234.4 to 238.7 MiB. All four met the footprint target. The median kernel-reported process peak was 238.0 MiB.

The 1 MiB REPL kept its database open for three passes and reached **254.2 MiB** peak charged memory, 9.6 MiB above the fresh-process threshold. That single process includes the first pass and both retained passes.

## Individual queries

Across the 113 query medians, `20dff38b` improved 58 compared with `b685f6d7`. The table shows the largest decreases and increases in elapsed time. Its values are independent per-query medians.

| Query | Jolt `b685f6d7` | Jolt `20dff38b` | Change | JVM `fc56446e` |
|---|---:|---:|---:|---:|
| 10a | 164.17 ms | 74.82 ms | -89.35 ms | 1059.77 ms |
| 10b | 66.06 ms | 6.78 ms | -59.28 ms | 167.97 ms |
| 25a | 128.85 ms | 79.81 ms | -49.04 ms | 976.20 ms |
| 25c | 155.15 ms | 111.30 ms | -43.85 ms | 332.69 ms |
| 18c | 215.20 ms | 176.06 ms | -39.13 ms | 1197.95 ms |
| 19a | 185.37 ms | 268.18 ms | +82.80 ms | 689.96 ms |
| 25b | 148.73 ms | 219.36 ms | +70.63 ms | 34.12 ms |
| 7a | 232.54 ms | 294.11 ms | +61.57 ms | 585.62 ms |

With the join-order change already present, enabling the prepared indexes added 0.194 s in the fresh-process medians and reduced peak charged memory by 166.6 MiB. These figures compare `c9b3b37d` and `20dff38b` in the same eight rounds.

Sol’s isolated change moved `10b` from 66.1 → 6.6 ms in the fresh medians. The instrumented planner counted 17,218 candidate movie postings there. Query `19a` moved from 185.4 → 267.3 ms fresh and 184.6 → 192.9 ms on the held-open handle. The isolated work counters located the one-time role-range setup at `19a` after the join-order change. The raw traces and original-order observations are in the [capture archive](captures.tar.gz).

Two of the largest fresh-process increases followed the mapped indexes. With join ordering held fixed, `7a` took 231.7 ms with private indexes and 294.1 ms with mapped ones. For `25b` the corresponding figures were 148.0 and 219.4 ms. On the combined build their two held-open passes averaged 7.1 and 31.2 ms. This places the extra time on the first pass through these reference indexes. [Per-query medians](per-query.csv) · [Held-open query times](retained-per-query.csv)

A separate instrumented process per budget counted candidate-file traffic in the combined executor. The default 32 MiB limit created 0 temporary files, wrote 0.0 MiB and read 0.0 MiB. The 1 MiB limit created 57 temporary files, wrote 143.8 MiB and read 303.2 MiB. These counts are logical reads and writes through the candidate-file API. The operating system may serve them from cache. Both diagnostic passes matched all 113 answers. Timing in the tables used the uninstrumented executable.

The host page cache was shared. Fresh processes at `b685f6d7` reported 0–5 kernel-reported page faults and `20dff38b` reported 0–11,478. The paired rounds preserve the run-to-run variation in the [measurement file](summary.json).

![IMDb JOB latency by query family. Jolt is orange and JVM Datalevin is green.](job-family-latency.svg)

[All 113 query variants](job-query-latency.svg) · [Family chart as PNG](job-family-latency.png) · [Per-query chart as PNG](job-query-latency.png) · [Targets chart as PNG](job-targets.png)

The four-engine chart carries forward the saved PostgreSQL 18.6 and SQLite 3.51.1 measurements. SQLite had nine 60-second timeouts and nine other default LIKE differences. The original case-sensitive diagnostic matched those nine completed answers. Family bars sum per-query medians. Whole-suite figures are medians of the timed suite totals. [Control data and provenance](../2026-12-07-job-followup/README.md)

## Protocol and reproduction

Every new timing came from Jolt v0.8.33 running serially on the 14-core M4 Pro with 24 GiB RAM. Each Jolt process reopened the full transactional IMDb snapshot at revision 21, counted **277,878,454 datoms**, and evaluated the original forms at public `d/q`. Fresh elapsed time sums the wall clocks around query evaluation and realization. Verification and writing the result rows happen outside these clocks. Each held-open REPL did one complete first pass and two more on the same database. The fresh processes followed in a balanced order with each commit appearing in every slot equally often. Peak charged memory and RSS are medians of the per-process peaks sampled every 100 ms from launch through shutdown. The database file had the same SHA-256 before and after the experiment. The archive includes the macOS kernel memory high-water marks and per-process page faults.

An independent EDN reader verified the query sequence and every returned relation across **44 complete Jolt passes (4,972 answers)** in the comparison. JVM metrics and per-query data came from checksummed receipts published at `c01d0a65`. [Fresh per-query medians](per-query.csv) · [Same-handle passes](retained-per-query.csv) · [Checksummed captures and replay scripts](captures.tar.gz)

Extract `captures.tar.gz` and enter `replay/`. With Babashka and Python installed, run `python3 collect.py OUTPUT` and `python3 memory_budget.py collect OUTPUT` to independently check the raw observations and regenerate the tables. Run `python3 make_report.py OUTPUT` and `python3 plot_job.py OUTPUT` with Matplotlib available to reproduce the report and charts.

For new observations, place the replay scripts, fixtures, control receipts, commit list and metadata in a new directory. Copy `config.example.json` to `config.json` and supply the local Jolt v0.8.33 binary, native DLMDB library and headers, reopened revision-21 database, and two initially empty index workspaces. Freeze each measured SHA with `python3 freeze.py REPO SHA`, then run `python3 source_receipts.py`, `python3 prepare.py`, `python3 check_mapped.py`, `python3 run_matrix.py --host-samples`, and `python3 memory_budget.py run`. The original 21-table loader and revision checks are documented in the [transactional JOB fixture](../../../../examples/jolt/parity/transactional-job/README.md).
