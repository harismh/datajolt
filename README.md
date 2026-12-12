<h1 align="center">
  <a href="assets/javelin-logo.png">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="assets/javelin-banner-d.jpeg">
      <source media="(prefers-color-scheme: light)" srcset="assets/javelin-banner-l.jpeg">
      <img src="assets/javelin-banner-l.jpeg" alt="Javelin" width="100%">
    </picture>
  </a>
</h1>

Javelin is a native [jank](https://jank-lang.org/) port of
[Datalevin](https://github.com/datalevin/datalevin), an embedded Datalog
database. The [`javelin.core` API](src/javelin/core.jank) exposes
transactions, queries, search and named key-value stores. The importer and
query engine run in jank and access storage through the DLMDB C API.

## Performance on Join Order Benchmark (JOB)

Javelin ran all **113 queries** from the
[Join Order Benchmark](https://github.com/harismh/javelin/tree/master/benchmarks/JOB-bench)
over **277,878,454 IMDb facts** in **3.977 seconds**. Across eight
consecutive runs after warm-up, Javelin took **96.4% less time** than
PostgreSQL 18.6 and had an **80.3% smaller peak physical footprint**.

| Engine | Suite time | Peak physical footprint |
| --- | ---: | ---: |
| **Javelin** | **3.977 s** | **201.0 MiB** |
| Datalevin | 49.081 s | 2,446.0 MiB |
| PostgreSQL 18.6 | 109.386 s | 1,019.0 MiB |
| SQLite 3.51.1 | ≥ 846.094 s | 115.7 MiB |

![JOB query times by family for Javelin, Datalevin, PostgreSQL and SQLite](benchmarks/JOB-bench/results/2026-12-12-paired/job-family-latency.svg)

[All 113 queries](benchmarks/JOB-bench/results/2026-12-12-paired/job-query-latency.svg) ·
[Per-query timings](benchmarks/JOB-bench/results/2026-12-12-paired/per-query.csv) ·
[Time and footprint by run](benchmarks/JOB-bench/results/2026-12-12-paired/runs.csv) ·
[Method and reproduction](benchmarks/JOB-bench/results/2026-12-12-paired/README.md)

Javelin had a lower median than PostgreSQL on **106 of 113 queries**. Its largest
gain came on query 16b, which took 81.4 ms in Javelin and 9.44 s in
PostgreSQL. PostgreSQL had its biggest lead on query 6c, finishing in
3.8 ms to Javelin's 28.1 ms.

### How we measured

On December 12, 2026, Javelin and PostgreSQL each ran one warm-up and eight
consecutive passes on a 14-core Apple M4 Pro with 24 GiB of RAM. We timed queries
through result collection and sampled physical footprint every 100 ms
during those same passes. The table reports the median suite time and
median peak footprint for Javelin and PostgreSQL.

[Run order mattered](benchmarks/JOB-bench/results/2026-12-12-paired/README.md#run-order).
When we alternated which engine ran first, the median was **6.830 s** for
Javelin and **103.040 s** for PostgreSQL. All 3,616 timed answers across
both experiments matched their references.

Physical footprint measures memory charged by macOS. It generally excludes
clean file-backed pages, including much of Javelin's mapped data.
PostgreSQL includes the client, server and workers.

The [Datalevin and SQLite results](benchmarks/JOB-bench/results/2026-12-07-job-range-scans/README.md)
come from December 6–7 on the same machine. SQLite includes its JDBC host.
Its time is a lower bound because nine queries hit the 60-second limit.
Nine other answers differed under SQLite's default `LIKE` semantics.

### Where the time went

The first jank build decoded text for movies that other joins would discard.
Pruning candidates before reading strings, skipping empty ranges and checking
UTF-8 byte lengths before comparing strings cut the suite median from
[13.150 s to 5.035 s](benchmarks/JOB-bench/results/2026-12-12-jank/README.md).

A separate [SIMD experiment](benchmarks/JOB-bench/results/2026-12-12-jank-simd/README.md)
compared that build with two new versions. Checking 16 presence bits at
once reduced the median from 5.087 s to 4.657 s. Checking four reference
IDs at a time on dense columns brought it to **4.090 s**. The combined
build took **19.6% less time** than the baseline in the same experiment.

## Performance on STATS-CEB

Javelin completed all **146** [STATS-CEB queries](benchmarks/stats-ceb/README.md)
in a median of **0.565 seconds**. Datalevin 1.2.11 took
**10.76× as long** in its fastest measured configuration, with a warm JVM
and plan reuse enabled. Javelin had a lower median on every query in all
three comparisons.

| Engine | Process and plans | Median suite time | Time relative to Javelin |
| --- | --- | ---: | ---: |
| **Javelin** | Fresh native process, fresh plans | **0.565 s** | **1.00×** |
| Datalevin | Fresh JVM, fresh plans | 7.710 s | 13.65× |
| Datalevin | Warm JVM, fresh plans | 6.471 s | 11.45× |
| Datalevin | Warm JVM, plan reuse enabled | 6.081 s | 10.76× |

[Per-query medians](benchmarks/stats-ceb/results/2026-12-12/datalevin/per-query.csv) ·
[Pass times](benchmarks/stats-ceb/results/2026-12-12/datalevin/runs.csv) ·
[Measurement details](benchmarks/stats-ceb/README.md#measurement)

We ran the engines in separate sessions on the same M4 Pro. Each setup
ran one warm-up and eight measured passes. All **4,672 timed counts**
matched the published answers. We timed planning and execution after
startup and data loading. Javelin read memory-mapped typed columns.
Datalevin used its standard indexes with result caching disabled.

The dataset has 1,029,842 rows across eight tables. Query 58 joins six
of them and counts **17,849,233,970 combinations**. By counting matches
on each branch of the join tree, Javelin computed that total in a median
of **5.65 ms**.

## How Javelin works

An ordinary [connection](src/javelin/store.jank) keeps entity and attribute
maps in memory. Calling `d/db` checks for new commits and returns an immutable
snapshot. For large, read-only queries, Javelin can read typed columns
directly from a DLMDB transaction, as JOB does. STATS-CEB reads the same
column format from memory-mapped files.

### Typed column importer

The [importer](src/javelin/columns.jank) uses a schema to convert a stream of
entity–attribute–value facts into columns. It accepts attributes with at most
one value per entity.

1. The first pass counts facts and finds each attribute's entity ID range.
   References and pool offsets use 32 bits when they fit and 64 bits otherwise.
2. The second pass writes fixed-width cells at positions relative to the
   column's lowest entity ID. A presence bitmap distinguishes missing values
   from zero and catches duplicates. Strings and pairs of integers live in
   a shared pool.

After validating the counts, the importer publishes the directory with an
atomic rename. Applications can memory-map the files or load disjoint groups
of attributes into [DLMDB](src/javelin/columns/transactional.jank).

### Reading columns after a transaction

`d/with-transactional-columns` borrows the imported columns and reads any
later changes in one DLMDB read transaction. The [writer](src/javelin/store.jank)
stores the current attributes for each changed entity. An empty record
marks a deletion. A reader sees the same revision throughout its callback,
even if another transaction commits. Collect results inside the callback.

The [overlay](src/javelin/columns/overlay.jank) compares those records with
the base and borrows unchanged columns directly. When the changed columns
and any required string or tuple pools fit a 64 MiB copy budget, the reader
patches private copies and can still run SIMD queries. If a change exceeds
that budget or cannot use the column encoding, the general evaluator merges
the base and replacement records as it scans.

### Query planner

The [general evaluator](src/javelin/query.jank) uses bound variables and
estimated match counts to pick the next clause. For typed columns, the
[planner](src/javelin/query/semijoin.jank) recognizes queries where the
references form a tree. The result determines how it evaluates that tree.

Given a typed snapshot `db`, this query finds the alphabetically first title
among films with both an actor credit and a director credit.

```clojure
(require '[javelin.core :as d])

(d/q '[:find (min ?title)
       :where [?film :movie/title ?title]
              [?a :credit/movie ?film] [?a :credit/role "actor"]
              [?d :credit/movie ?film] [?d :credit/role "director"]]
     db)
```

A film with 20 actors and two directors has 40 matching pairs. The query
only needs to know whether each kind of credit exists. The
[semijoin reducer](src/javelin/query/reduce_tree.jank) keeps a candidate mask
for each entity variable. It removes films missing either credit and finds
the minimum title among the survivors without building the pairs.

When a query asks for values from several branches, a second pass carries
restrictions back down just those branches. Each minimum can come from a
different row.

On large branches the reducer applies cheap numeric comparisons early and
delays [text filters](src/javelin/query/text_scan.jank) until joins have
narrowed the candidates.

Change the projection to `:find ?film ?a ?d` and call `d/count-query`.
The [count executor](src/javelin/query/count_tree.jank) multiplies the
number of actor credits by the number of director credits for each film
and sums across films. The example contributes 20 × 2 = 40 without
allocating 40 pairs.

This works when `:find` lists every entity variable or the query has only
a `:where` clause. Projecting only `?film` requires distinct results.
That query and other unsupported shapes use the general evaluator, where
large joins can require substantially more memory.

### Search

[Datalog search](src/javelin/search.jank) reads the same snapshot as the
rest of the query. `idoc-match` checks structured documents, `fulltext`
builds postings for the requested terms, and `vec-neighbors` ranks vectors
by exact squared Euclidean distance using float32 components.

For repeated text searches, the [standalone index](src/javelin/search/lexical.jank)
persists term-to-document postings in a named key-value database. Both text
paths [rank documents](src/javelin/search/ranked_text.jank) by the number
of matching terms, then by TF-IDF within each group.

### Write-ahead journal

With `{:wal? true}`, the [journal](src/javelin/wal.jank) records each
transaction's key-value mutations in a checksummed frame and calls `fsync`
before DLMDB commits. DLMDB stores the last applied sequence number in the
same transaction as the data.

On reopen, recovery checks the sequence and checksums, replays complete
frames beyond that marker and trims an incomplete final frame. One process
owns the journal. It supports ordinary on-disk Datalog and key-value writes.
Loading binary columns in bulk requires a store without journaling.

### Loopback service

The [server](src/javelin/server.jank) listens on `127.0.0.1`. A
[`javelin://` client](src/javelin/remote_client.jank) authenticates against a
file that grants read and write access per user and store. Each session
holds its snapshots and prepared queries on the server. Closing the session
invalidates those handles.

The [wire protocol](src/javelin/remote_wire.jank) carries EDN in frames of
up to 16 MiB. Credentials travel in clear text, so use the service only on
a trusted local machine.

## What's missing from the Datalevin port

### Benchmarks

[JOB](benchmarks/JOB-bench/README.md) and
[STATS-CEB](benchmarks/stats-ceb/README.md) exercise read-only joins
over imported columns. The other 12 suites in [Datalevin at `fc56446e`](https://github.com/datalevin/datalevin/tree/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks)
still need jank runners and result checks.

- **Joins and analytics** — TPC-H and the TPC-DS-derived DSB workload.
- **Graph queries and rules** — LDBC SNB interactive reads, OpenRuleBench,
  Math Genealogy and DataScript.
- **Writes and concurrency** — Write, YCSB-style workloads and the
  TPC-C-derived transaction benchmark.
- **Search and access paths** — iDOC, Wikipedia full-text search and the
  access-path benchmark for adaptive limits and top-k queries.

### Indexes

Both databases expose `:eav` and `:ave` datom orders. Datalevin also
maintains four kinds of [secondary index](https://github.com/datalevin/datalevin/blob/fc56446e29e0384e4ce5e373c29b6c524c263255/src/datalevin/secondary_index.clj)
as transactions add and retract facts.

| Index | Javelin today | Still missing |
| --- | --- | --- |
| Full-text | Datalog builds postings at query time. The standalone search engine persists them. | Automatic updates on Datalog writes and term positions for phrase search. |
| Documents (iDOC) | `idoc-match` checks each document for the attribute. | A persistent index of nested paths and values to narrow the candidate set. |
| Vectors | `vec-neighbors` scans vectors and computes exact squared Euclidean distances. | A persistent HNSW graph for approximate nearest-neighbor search. |
| Embeddings | Applications compute and supply their own vectors. | `:db/embedding` to generate and index vectors from strings and return the source datoms. |

Javelin also lacks Datalevin's durable queue for asynchronous index
updates, [custom sort keys](https://github.com/datalevin/datalevin/blob/fc56446e29e0384e4ce5e373c29b6c524c263255/doc/custom-data.md)
for user-defined types and
`index-attr`, which backfills AVE when an attribute was originally declared
with `:db/noindex true`.

### Large queries and deployment

Javelin keeps query intermediates in memory and journals transactions
individually. Disk spilling, group commit, read replicas and automatic
failover remain unported. The [server](#loopback-service) currently serves
local clients only.

## What's next

### A Datalog-to-jank compiler

The goal is to **compile repeated Datalog queries directly into jank**.
The [semijoin planner](src/javelin/query/semijoin.jank) already represents
joins, filters and projections as data. A compiler could use the schema and
column layout to turn that plan into ordinary jank forms. Those forms
would serve as the intermediate representation. `d/explain` could show
the plan and the generated jank code side by side.

```text
Datalog query → optimized plan → jank forms → native function
                                                    ↑
                                  parameters + DLMDB snapshot at revision N
                                                  ╱     ╲
                                  immutable columns     committed changes
```

A first experiment would find the earliest release year after a cutoff.

```clojure
[:find (min ?year)
 :in $ ?cutoff
 :where [?film :movie/year ?year]
        [(> ?year ?cutoff)]]
```

One generated loop could skip missing years, apply the cutoff and track
the minimum. [`d/prepare-q`](src/javelin/core.jank) could cache that
function by plan shape, column types and widths. Each call would supply
the cutoff and a snapshot, so the same code could run across revisions
without retaining pointers to old data.

Following [Gravity's approach](https://pgrust.com/blog/programming-at-light-speed/),
we'd benchmark the generated loop against a hand-written loop and the
existing SIMD executor with the same cutoff. Timing compilation separately
would tell us how many calls it takes to recover that cost.

### Choosing what to compile

- **Index lookup or column scan.** Javelin exposes
  [Datalevin's `EAV` and `AVE` orders](https://datalevin.org/docs/15-index-architecture).
  The [typed columns](src/javelin/columns.jank) add an `AEV` layout. For
  the year filter, the planner could choose an `AVE` seek when few films
  qualify or a sequential scan when most do.
- **Graph traversal.** For `[101 :knows ?x] [?x :knows 104]`, generated
  code could intersect packed lists of outgoing and incoming references.
  Adding a reverse index in [Datomic's `VAE` order](https://docs.datomic.com/indexes/index-model.html)
  would also allow one scan to find incoming references across attributes.
- **Multiple values and aggregates.** Packed values and per-entity offsets
  would let the compiler generate loops over `:db.cardinality/many`.
  For sums and grouped results, generated code could reuse the branch
  counts from the [film example](#query-planner) to weight each film's
  contribution. Projecting fewer variables may require deduplication.
- **Overlays and compaction.** Tracking [changes](src/javelin/columns/overlay.jank)
  by block would let generated code scan unchanged blocks directly
  and merge updates only where needed. Compaction would fold changes into
  a new base while active readers finish on their original snapshot.

## Run locally

On Apple silicon with the macOS command line tools, run these commands from
the repository root.

```sh
brew install jank-lang/jank/jank
script/build-jank-dlmdb
script/jank repl
```

The [jank guide](examples/jank/README.md) covers the first transaction,
column imports, server configuration and current limits. Run
[`script/test-jank`](script/test-jank) for the regression suite.

## Credits

- Huahai Yang and the [Datalevin](https://github.com/datalevin/datalevin)
  contributors built the original database and translated JOB to Datalog.
  Javelin uses their [DLMDB](https://github.com/datalevin/dlmdb) storage engine.
- The [jank](https://jank-lang.org/) team provides Javelin's native compiler
  and runtime. The [earlier rewrite](https://github.com/harismh/javelin/tree/b4480dfcdab43a7018a2003b0de02c887519c3bd)
  paired [Jolt](https://github.com/jolt-lang/jolt) with a C++ column engine.
- Viktor Leis and coauthors introduced the
  [Join Order Benchmark](https://github.com/gregrahn/join-order-benchmark)
  in [How Good Are Query Optimizers, Really?](https://www.vldb.org/pvldb/vol9/p204-leis.pdf).
- The [STATS-CEB authors](https://github.com/Nathaniel-Han/End-to-End-CardEst-Benchmark/tree/670cb8d4bf4cbfa32f94fdf17f33973d3fd67d1b)
  published the simplified dataset, SQL queries and reference counts.
  Javelin adapts [Datalevin's translation to Datalog](https://github.com/datalevin/datalevin/blob/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/stats-ceb/scripts/prepare.py).

[Eclipse Public License 2.0](LICENSE)
