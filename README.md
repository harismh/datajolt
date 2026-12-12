<img align="right" src="logo-javelin.png" width="112" alt="Javelin logo">

# Javelin

Javelin is a native [jank](https://jank-lang.org/) port of
[Datalevin](https://github.com/datalevin/datalevin), an embedded Datalog
database. The [`datalevin.core` API](src/datalevin/core.jank) exposes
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

An ordinary [connection](src/datajolt/store.jank) keeps entity and attribute
maps in memory. Calling `d/db` checks for new commits and returns an immutable
snapshot. For large, read-only queries, Javelin can read typed columns
directly from a DLMDB transaction. JOB uses this second path.

### Typed column importer

The [importer](src/datajolt/columns.jank) uses a schema to convert a stream of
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
of attributes into [DLMDB](src/datajolt/transactional_columns.jank).

### Reading columns after a transaction

`d/with-transactional-columns` borrows the imported columns and reads any
later changes in one DLMDB read transaction. The [writer](src/datajolt/store.jank)
stores the current attributes for each changed entity. An empty record
marks a deletion. A reader sees the same revision throughout its callback,
even if another transaction commits. Collect results inside the callback.

The [overlay](src/datajolt/column_overlay.jank) compares those records with
the base and borrows unchanged columns directly. When the changed columns
and any required string or tuple pools fit a 64 MiB copy budget, the reader
patches private copies and can still run SIMD queries. If a change exceeds
that budget or cannot use the column encoding, the general evaluator merges
the base and replacement records as it scans.

### Query planner

The [general evaluator](src/datajolt/query.jank) uses bound variables and
estimated match counts to pick the next clause. For typed columns, the
[planner](src/datajolt/query/semijoin.jank) recognizes a more specific case
where the references form a tree and the query asks for one or more minima.

Given a typed snapshot `db`, this query finds the alphabetically first title
among films with both an actor credit and a director credit.

```clojure
(require '[datalevin.core :as d])

(d/q '[:find (min ?title)
       :where [?film :movie/title ?title]
              [?a :credit/movie ?film] [?a :credit/role "actor"]
              [?d :credit/movie ?film] [?d :credit/role "director"]]
     db)
```

A film with 20 actors and two directors has 40 matching pairs. The query
only needs to know whether each kind of credit exists. The
[semijoin reducer](src/datajolt/query/reduce_tree.jank) keeps a candidate mask
for each entity variable. It removes films missing either credit and finds
the minimum title among the survivors without building the pairs.

When a query asks for values from several branches, a second pass carries
restrictions back down just those branches. Each minimum can come from a
different row.

On large branches the reducer applies cheap numeric comparisons early and
delays [text filters](src/datajolt/query/text_scan.jank) until joins have
narrowed the candidates. Unsupported query shapes fall back to the general
evaluator, where large joins can use substantially more memory.

### Search

[Datalog search](src/datajolt/search.jank) reads the same snapshot as the
rest of the query. `idoc-match` checks structured documents, `fulltext`
builds postings for the requested terms, and `vec-neighbors` ranks vectors
by exact squared Euclidean distance using float32 components.

For repeated text searches, the [standalone index](src/datajolt/search/lexical.jank)
persists term-to-document postings in a named key-value database. Both text
paths [rank documents](src/datalevin/jolt/ranked_text.cljc) by the number
of matching terms, then by TF-IDF within each group.

### Write-ahead journal

With `{:wal? true}`, the [journal](src/datajolt/wal.jank) records each
transaction's key-value mutations in a checksummed frame and calls `fsync`
before DLMDB commits. DLMDB stores the last applied sequence number in the
same transaction as the data.

On reopen, recovery checks the sequence and checksums, replays complete
frames beyond that marker and trims an incomplete final frame. One process
owns the journal. It supports ordinary on-disk Datalog and key-value writes.
Loading binary columns in bulk requires a store without journaling.

### Loopback service

The [server](src/datalevin/server.jank) listens on `127.0.0.1`. A
[`dtlv://` client](src/datajolt/remote_client.jank) authenticates against a
file that grants read and write access per user and store. Each session
holds its snapshots and prepared queries on the server. Closing the session
invalidates those handles.

The [wire protocol](src/datajolt/remote_wire.jank) carries EDN in frames of
up to 16 MiB. Credentials travel in clear text, so use the service only on
a trusted local machine.

## Major commits

The first native implementation paired Jolt with a C++ column engine.
The jank port keeps the JVM and Jolt implementations available for comparison.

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

## What's next

The goal is to let `d/q` choose between index lookups, column scans and
graph traversal while every part of the query sees the same revision.

### Smaller overlays and compaction

Today a single changed value can require copying a whole column or
switching to a general scan. Each Datalog addition or retraction already
identifies an entity and attribute, and the schema tells the writer how to
encode the value. Recording those changes by column and block would let
the planner reuse untouched blocks of large columns.

```text
                       Datalog API
                            │
                     Unified planner
                            │
               DLMDB snapshot at revision 12
                ┌───────────┴───────────┐
        Immutable columns       Transaction delta
           Revision 10           Revisions 11–12
```

Consider the film query above. At revision 10, a film has an actor credit
but no director. Adding a director at revision 11 makes the film eligible.
Retracting that credit at revision 12 removes it from consideration. A
reader holding revision 11 still sees the director.

**Compaction** would periodically fold changes into a new immutable base,
bounding the work needed to open a new snapshot. Existing readers could
finish against the base they opened.

### Choosing an access path

Javelin's [`d/datoms`](src/datalevin/core.jank) accepts the same two
[index orders as Datalevin](https://datalevin.org/docs/15-index-architecture),
`:eav` and `:ave`. The [typed columns](src/datajolt/columns.jank) give the
planner another way to read the same facts. Their layout follows `AEV`
because the attribute selects an array and the entity ID locates a cell.

| Order | Example | Javelin support |
| --- | --- | --- |
| `EAV` | Read all attributes of person 101 | Public index order |
| `AVE` | Find films released in 1999 | Public index order |
| `AEV` | Scan release years in entity order | Typed column layout |
| `VAE` | Find all incoming references to person 104 | Proposed reverse index |

These orders also appear as the first three fields of
[Datomic's four indexes](https://docs.datomic.com/indexes/index-model.html),
where the final `T` sorts by transaction.

For a selective year filter, `AVE` can seek directly to the matching
values. When most films qualify, scanning a contiguous array of years
may be cheaper. The planner could use estimated match counts to choose.

For a known relationship, `[?person :knows 104]` already has an `AVE`
lookup. With packed lists in both directions, the planner could answer
`[101 :knows ?x] [?x :knows 104]` by intersecting two lists.

```text
Outgoing from 101    [102, 103]
Incoming to 104      [103]
Intersection         [103]
```

A reference-only `VAE` index would help when the relationship is unknown.
It could find incoming `:knows`, `:manages` and `:mentors` links to 104 in a
single range scan. The two remaining orders, `EVA` and `VEA`, would need
to justify their storage and write costs on a specific workload.

### More queries on typed columns

- **Multiple values per entity.** For `:db.cardinality/many`, store values
  in a packed array with offsets marking each entity's range.
- **Counts, sums and grouped results.** Extend the planner to track which
  combinations of values contribute to each result. The film query only
  needs to establish that both credits exist. A query returning distinct
  actor–director pairs must preserve all 40 combinations in that example.

### Compiling repeated queries with jank

The [column planner](src/datajolt/query/semijoin.jank) already represents
joins and filters as data. Following the approach behind
[pgrust's Gravity engine](https://pgrust.com/blog/programming-at-light-speed/),
we could lower that plan to a small, typed intermediate representation (IR)
expressed as Lisp forms. The first experiment would generate jank code
from those forms. For example, one loop could check for a release year,
apply a cutoff and track the earliest qualifying year.

For prepared queries, we could cache the compiled loop by plan shape and
column layout, passing parameters and the current snapshot at execution.
Benchmarking a hand-written loop alongside the existing SIMD executor
would show how much time is left to save. Measuring compilation and repeat
calls separately would tell us how many executions justify compiling.

## Run locally

On Apple silicon with the macOS command line tools, run these commands from
the repository root.

```sh
brew install jank-lang/jank/jank
script/build-jank-dlmdb
script/jank repl
```

The [jank guide](examples/jank/README.md) covers the first transaction,
column imports, server configuration and compatibility limits. Run
[`script/test-jank`](script/test-jank) for the regression suite.

[License](LICENSE)
