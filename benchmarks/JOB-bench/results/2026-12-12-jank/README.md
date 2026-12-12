# IMDb JOB on five engines

**jank took 5.035 seconds** for all 113 original queries, down from
13.150 seconds before tuning. All 904 timed results matched the archived
answers across eight fresh processes. The fastest pass took 4.970 seconds
and the slowest took 5.165 seconds.

![Latency by query family across jank, Jolt, JVM Datalevin, PostgreSQL and SQLite](job-family-latency.svg)

[Family PNG](job-family-latency.png) · [All 113 queries as SVG](job-query-latency.svg) ·
[All 113 queries as PNG](job-query-latency.png) · [Per-query values](per-query.csv) ·
[Suite totals and hashes](summary.json) · [Tuning results](tuning.csv)

| Engine | Suite time | Measurement |
| --- | ---: | --- |
| jank 0.1-alpha | 5.035 s | December 12, 2026, median of eight fresh processes |
| Jolt Datalevin `b4480dfc` | 6.346 s | Archived December 7 |
| JVM Datalevin `fc56446e` | 49.081 s | Archived December 7 |
| PostgreSQL 18.6 | 172.430 s | Archived December 7 |
| SQLite 3.51.1 | ≥ 846.094 s | Archived December 6, including nine 60-second cutoffs |

Only jank was measured in this comparison. The other four series come from
the [December 7 range-scan experiment](../2026-12-07-job-range-scans/README.md).
All five used the same 14-core Apple M4 Pro with 24 GiB of RAM. The runs took
place on different days. jank took 20.7% less time than the archived Jolt
median. The JVM median was 9.75 times the jank median. The jank per-query
median beat the archived Jolt time on 70 queries and the JVM time on 101.

The family chart sums per-query times within each family. Its jank bars sum
to 5.032 s. The legend reports the median of complete passes, which is
5.035 s for jank. SQLite's hatched bars include timeouts. Open circles flag
the nine completed SQLite cases where the default LIKE behavior changed the
answer, or a family containing such a case.

## Memory

jank used **27.6% less peak physical memory than Jolt** and **91.8% less
than the JVM**. The macOS physical footprint measures memory charged to
the process. Resident set size (RSS) also includes resident file mappings.

| Engine | Peak physical footprint | Peak RSS | Measured runs |
| --- | ---: | ---: | ---: |
| jank | 201.1 MiB | 2.480 GiB | 8 |
| Jolt | 278.0 MiB | 2.768 GiB | 8 |
| JVM | 2,446.0 MiB | 7.347 GiB | 4 |
| PostgreSQL | 999.8 MiB | 0.978 GiB | 1 |
| SQLite | 115.7 MiB | 1.006 GiB | 1 |

We measured jank separately from the latency runs. After one priming pass,
the archived `replay/memory.py` sampler recorded the whole process every
100 ms. All 904 answers matched. The table gives the median of each run's
sampled peak for engines with multiple runs. The other four measurements
come from the [archived controls](../2026-12-07-job-range-scans/summary.json).
PostgreSQL includes its server, workers and client, so summed RSS can count
shared pages more than once. SQLite includes its JDBC host.

[Per-run peaks and kernel counters](memory.json) · [All 389 jank samples](memory-samples.csv)

## Where the time went

The [initial eight passes](baseline/summary.json) and the final eight used
the same input files and query order. Tuning cut the median suite time by
**61.7%**. Per-query medians improved on 102 of 113 queries. Query 10b had
the largest regression, rising from 60.0 to 71.2 ms.

An [intermediate build](early-text/summary.json) applied text predicates
early on highly connected join nodes. Its suite median was 5.476 s, but
it scanned millions of titles before the smaller joins had discarded most
candidates. We kept early numeric comparisons and deferred string predicates
on large nodes. Query 13b dropped from 137.4 to 37.4 ms, 30b from 123.7 to
57.6 ms, and 31b from 125.6 to 60.2 ms. The
[intermediate per-query data](early-text/per-query.csv) includes the same
four archived controls.

The first five rows show the biggest savings. The next four show where
jank still took the most extra time relative to Jolt. Positive gaps mean
Jolt was faster. Each value is a per-query median in milliseconds.

| Query | Initial jank | Tuned jank | Jolt | Tuned jank minus Jolt |
| --- | ---: | ---: | ---: | ---: |
| 5c | 404.5 | 22.4 | 20.2 | +2.2 |
| 3c | 401.9 | 26.0 | 31.4 | -5.4 |
| 21a | 369.8 | 33.7 | 4.3 | +29.4 |
| 21c | 367.3 | 33.3 | 13.2 | +20.1 |
| 27c | 366.4 | 33.7 | 14.3 | +19.4 |
| 10b | 60.0 | 71.2 | 6.6 | +64.6 |
| 7c | 73.3 | 82.3 | 46.8 | +35.5 |
| 30b | 222.0 | 57.6 | 23.6 | +34.0 |
| 6c | 100.0 | 36.9 | 3.7 | +33.1 |

The [full comparison](tuning.csv) ranks all 113 queries by their remaining
gap to Jolt. The largest initial gaps included queries 3c, 5c, 21a, 21c and
27c. Each tests movie information against a list of strings. On a large
branch of the join, the initial implementation decoded text even for movies
that other branches had already ruled out.

* The [join reducer](../../../../src/datajolt/query/reduce_tree.jank) uses
  filters and earlier branches to restrict the rows that a large child must
  examine. It reuses reference bounds within each open snapshot.
* The [candidate scans](../../../../src/datajolt/query/masks.jank) skip
  inactive bytes and intersect referenced IDs in place. Multiple matches
  for the same reference preserve the same single membership bit.
* The [text evaluator](../../../../src/datajolt/query/text_scan.jank)
  checks byte lengths before probing a set of UTF-8 string views. It handles
  empty lists and singletons directly.

The selection rules use column types, sizes, join structure and the number
of surviving rows. The [regression suite](../../../../test/jank/reduction.jank)
compares 31 other queries with ordinary Datalog over sparse and partially
populated data.

## What ran

The [jank entry point](../../jank/job_bench.jank) opens a read-only
transaction on an APFS clone of the original revision 21 DLMDB store
with 277,878,454 facts. The SHA-256 hash of `data.mdb` matched the archived
`replay/evidence/database.json` before and after testing. The original
query order comes from `replay/replayed-queries.edn`. Expected rows are
keyed by query name from `replay/heldout/orders/reverse-b4480dfc-1/rows.ednl`.
Both files are in the [original capture archive](../2026-12-07-job-range-scans/captures.tar.gz).

jank compiled the program ahead of time with `-O 3`. One verified pass primed
the OS file cache before the eight reported processes reopened the store.
A monotonic clock measured each public `d/q` call and conversion of its rows
to a vector. Process startup,
opening the database, loading forms, checking results, and printing rows are
outside the clocks. Processes ran one at a time. The jank planner recognizes
acyclic minimum queries by their structure and reduces their joins over the
borrowed columns. It does not consult the chart, the saved answers or
Jolt's reference sidecars.

Each `round-*.ednl` file records the original execution order, elapsed
nanoseconds and realized rows. The [collector](../../jank/benchmark.py)
rechecks each saved row and combines per-query medians with the
[unchanged four-engine data](../2026-12-07-job-range-scans/per-query.csv).

## Reproduce

From the repository root, recheck and redraw the published figures with
Python and Matplotlib. These commands require neither a database nor a running engine.

```sh
out=benchmarks/JOB-bench/results/2026-12-12-jank
python3 benchmarks/JOB-bench/jank/benchmark.py "$out/baseline" --summarize
python3 benchmarks/JOB-bench/jank/benchmark.py "$out/early-text" --summarize
python3 benchmarks/JOB-bench/jank/benchmark.py "$out" --summarize
python3 benchmarks/JOB-bench/jank/render.py "$out"
```

To measure jank on a copy of the [transactional IMDb fixture](../../../jolt/parity/transactional-job/README.md),
set `JOB_STORE` to its directory. The collector checks the snapshot hash
before and after execution and requires a new output directory.

```sh
script/build-jank-dlmdb
script/build-jank-job
out=$(mktemp -d)/job
python3 benchmarks/JOB-bench/jank/benchmark.py "$out" \
  --store "$JOB_STORE" --binary target/jank/job/job-bench --runs 8 --prime
python3 benchmarks/JOB-bench/jank/render.py "$out"
```

The database is external to this repository. The [jank setup guide](../../../../examples/jank/README.md)
covers the compiler and build dependencies.
