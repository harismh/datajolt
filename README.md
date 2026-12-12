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

## Performance on IMDb

Javelin ran all **113 queries in 4.090 seconds** on the IMDb Join Order
Benchmark (JOB) over **277,878,454 facts**. The jank build took **35.5% less
time** and used **27.4% less peak physical memory** than the archived Jolt
build. All 904 timed answers across eight jank runs matched the reference.

| Engine | Suite time | Peak physical footprint | Peak RSS |
| --- | ---: | ---: | ---: |
| **Javelin on jank 0.1-alpha** | **4.090 s** | **201.9 MiB** | **2.481 GiB** |
| Jolt `b4480dfc` | 6.346 s | 278.0 MiB | 2.768 GiB |
| JVM Datalevin `fc56446e` | 49.081 s | 2,446.0 MiB | 7.347 GiB |
| PostgreSQL 18.6 | 172.430 s | 999.8 MiB | 0.978 GiB |
| SQLite 3.51.1 | ≥ 846.094 s | 115.7 MiB | 1.006 GiB |

![Query time by IMDb query family for jank, Jolt, JVM Datalevin, PostgreSQL and SQLite](benchmarks/JOB-bench/results/2026-12-12-jank-simd/job-family-latency.svg)

[All 113 queries](benchmarks/JOB-bench/results/2026-12-12-jank-simd/job-query-latency.svg) ·
[Per-query timings](benchmarks/JOB-bench/results/2026-12-12-jank-simd/per-query.csv) ·
[Memory samples](benchmarks/JOB-bench/results/2026-12-12-jank-simd/memory-samples.csv) ·
[Method and reproduction](benchmarks/JOB-bench/results/2026-12-12-jank-simd/README.md)

All five engines ran on the same 14-core Apple M4 Pro with 24 GiB of RAM.
The December 12, 2026 run measured jank and reused the other four results
from December 6–7. SQLite's total is a lower bound because nine queries hit
the 60-second limit. Nine completed SQLite queries returned different
answers under its default `LIKE` semantics.

The jank time is the median of eight fresh processes with a warm file cache.
Each timer covered the `d/q` call and collection of its result rows. Startup,
opening the database and verifying answers fell outside the timer.

Memory was sampled separately. The table shows the median peak for repeated
runs. Physical footprint measures memory charged by macOS. Resident set size
(RSS) also includes resident file mappings. PostgreSQL includes the client,
server and workers. SQLite includes its JDBC host.

### Where the time went

The first jank build decoded text for movies that other joins would discard.
Pruning candidates before reading strings, skipping empty ranges and checking
UTF-8 byte lengths before comparing strings cut the suite median from
[13.150 s to 5.035 s](benchmarks/JOB-bench/results/2026-12-12-jank/README.md).

The [SIMD experiment](benchmarks/JOB-bench/results/2026-12-12-jank-simd/README.md)
reran that build alongside two new versions. Checking 16 presence bits at
once reduced the median from 5.087 s to 4.657 s. Checking four reference
IDs at a time on dense columns brought it to **4.090 s**. The combined
build took **19.6% less time** than the baseline in the same experiment.

Javelin beat the archived Jolt build on 85 of 113 queries. The largest
remaining gap was query 10b at 51.3 ms on jank and 6.6 ms on Jolt.

## How Javelin works

An ordinary [connection](src/javelin/store.jank) keeps entity and attribute
maps in memory. Calling `d/db` checks for new commits and returns an immutable
snapshot. For large, read-only queries, Javelin can read typed columns
directly from a DLMDB transaction. JOB uses this second path.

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
[planner](src/javelin/query/semijoin.jank) recognizes a more specific case
where the references form a tree and the query asks for one or more minima.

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
narrowed the candidates. Unsupported query shapes fall back to the general
evaluator, where large joins can use substantially more memory.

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

## Major commits

The first native implementation paired Jolt with a C++ column engine.
The [earlier implementations](https://github.com/harismh/javelin/tree/d522c76d2cec89e24234f416a3f610a5a3343642)
and historical experiments are preserved in Git. The `archive/legacy-ports`
tag marks the last tree with the JVM, Jolt and C++ runtimes together.

| December 2026 (JST) | Commit | Change |
| --- | --- | --- |
| Dec 6, 08:02 | [`50e4b87f`](https://github.com/harismh/javelin/commit/50e4b87ff25880a019d7a4bc15a00a3643e1cf99) | Ran embedded transactions and indexed Datalog joins on Jolt. |
| Dec 6, 09:43 | [`b6404cad`](https://github.com/harismh/javelin/commit/b6404cada77af3ce913d86b36d3b7f080d6f37c2) | Added the C++ importer and aggregate queries over immutable columns. |
| Dec 6, 09:51 | [`9bef30a2`](https://github.com/harismh/javelin/commit/9bef30a2c76d5c90b5a730b90993c496cd57512d) | Replayed all 113 original JOB queries on the full IMDb data. |
| Dec 6, 12:36 | [`84982b35`](https://github.com/harismh/javelin/commit/84982b359b87cbd33a207aefaef5425b47e1875a) | Bounded intermediate results and added mixed-width column reads. |
| Dec 6, 15:26 | [`0d752431`](https://github.com/harismh/javelin/commit/0d752431caac84d89f4a83c793b9224771b84b83) | Added journal recovery for atomic key-value transactions. |
| Dec 6, 15:33 | [`3a41f0d1`](https://github.com/harismh/javelin/commit/3a41f0d1c863957f0c24bbf00204d6913cc13822) | Extended recovery to ordinary, explicit and bulk Datalog transactions. |
| Dec 6, 15:42 | [`4539b8fd`](https://github.com/harismh/javelin/commit/4539b8fddb0928c65381081c0e2f6975a29b7a2b) | Persisted lexical postings and ranked results from snapshots. |
| Dec 6, 15:55 | [`48ce514f`](https://github.com/harismh/javelin/commit/48ce514f72c629b4985e033f0a047ac09bd1e532) | Loaded typed IMDb columns into transactional DLMDB. |
| Dec 6, 17:44 | [`336d40d1`](https://github.com/harismh/javelin/commit/336d40d18ac4eee09e81651c29fad28fb0bfd2c2) | Added the authenticated loopback service. |
| Dec 7, 14:40 | [`b4480dfc`](https://github.com/harismh/javelin/commit/b4480dfcdab43a7018a2003b0de02c887519c3bd) | Added reference summaries and bounded scans in the Jolt build measured above. |
| Dec 7, 22:26 | [`8bac6fcc`](https://github.com/harismh/javelin/commit/8bac6fccb78af3571c8685e0bae024d5a45fdcf9) | Merged the Jolt port into `master`. |
| Dec 12, 13:51 | [`acafa626`](https://github.com/harismh/javelin/commit/acafa6266b382eb0411b96e8023451a205d6f93f) | Ported the runtime, importer and column query engine to jank and published the five-engine comparison. |
| Dec 12, 18:52 | [`d6e10405`](https://github.com/harismh/javelin/commit/d6e10405134f96fff78c4fb518bfa4cce8007aac) | Applied SIMD to presence filters and dense reference checks, cutting [median JOB time](benchmarks/JOB-bench/results/2026-12-12-jank-simd/README.md) from 5.087 s to 4.090 s. |
| Dec 12, 19:15 | [`720d33cc`](https://github.com/harismh/javelin/commit/720d33cce97a9572416028f286c4fd674f6cdc5b) | Kept typed columns available after transactions and reduced copying on DLMDB reads. |

## What's next

### A Datalog-to-jank compiler

The goal is to **compile repeated Datalog queries directly into jank**.
The [semijoin planner](src/javelin/query/semijoin.jank) already represents
joins, filters and minima as data. A compiler could use the schema and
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
  For counts, sums and grouped results, the planner must decide which
  combinations contribute. The [film title query](#query-planner) only
  tests whether both credits exist. Counting distinct actor–director pairs
  must account for all 40 combinations.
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

[License](LICENSE)
