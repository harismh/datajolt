# Javelin on jank

The [public API](../../src/datalevin/core.jank) keeps the `datalevin.core`
namespace. The implementation lives under [src/javelin](../../src/javelin).
jank compiles the transaction, storage, query and import code. The runtime
links the DLMDB C API and zlib. It does not load the JVM, Jolt, or the C++
column executor.

## Build and run

These steps were tested on Apple silicon with jank 0.1-alpha and the macOS
command line tools. Follow the [jank installation guide](https://book.jank-lang.org/getting-started/01-installation.html)
for the compiler. Run all commands from the repository root.

```sh
brew install jank-lang/jank/jank
script/build-jank-dlmdb
script/jank repl
```

The build checks out [DLMDB at the tested revision](https://github.com/datalevin/dlmdb/tree/32c59dd6e8eae08a7dd17ed8c2f0fa0a022bbec5)
and compiles its C sources into `target/jank`. To use your own build, set
`DLMDB_INCLUDE_DIR` to the directory containing `dlmdb.h` and
`DATALEVIN_DLMDB_LIBRARY` to the absolute path of the shared library.
`JANK` selects the compiler and `JANK_MODULE_PATH` adds source directories.
The launcher directs compiler caches to `target/jank` by default.

```clojure
(require '[datalevin.core :as d])

(def schema {:customer/name {:db/valueType :db.type/string}
             :order/customer {:db/valueType :db.type/ref}
             :order/total {:db/valueType :db.type/long}})

(d/with-conn [conn (d/create-conn nil schema)]
  (d/transact! conn [{:db/id -1 :customer/name "Jo"}
                     {:db/id -2 :order/customer -1 :order/total 42}])
  (d/q '[:find ?name ?total
         :where [?order :order/customer ?customer]
                [?customer :customer/name ?name]
                [?order :order/total ?total]]
       (d/db conn)))
;; #{["Jo" 42]}
```

Use a directory in place of `nil` for a persistent database.
[The sales example](sales.jank) checks a close and reopen in two processes.

```sh
dir=$(mktemp -d)
script/jank run examples/jank/sales.jank -- seed "$dir"
script/jank run examples/jank/sales.jank -- check "$dir" examples/jank/sales17.edn
```

## Connections and transactions

* `d/get-conn` reuses an open handle for the directory. `d/create-conn`
  creates an independent handle on the shared environment. Native operations
  use a process-wide recursive lock. Close handles with `d/close` or
  `d/with-conn`.
* `@conn` returns the last locally published immutable snapshot. `d/db` also
  checks for commits from other processes. Ordinary snapshots remain usable
  after a close. A view obtained through `d/with-db` is scoped to the callback.
* Bind `d/*sparse-fill*` to `true` around `d/fill-db` on a fresh or sparse disk
  store to persist revisioned EAV records. Supply explicit entity and reference
  IDs and declared attributes. Reads still materialize the current maps.
* `d/with-transaction` exposes a thread-bound write connection. Use that
  connection for nested writes. Call `d/abort-transact` on it to roll back.
  An exception leaving the body also rolls back. Explicit callbacks run once,
  so give them sufficient map space with `{:kv-opts {:mapsize 512}}` in MiB.
* `d/transact-async` and `d/transact-kv-async` order pending commits per
  handle. Closing a handle drains its writes. A callback runs after its commit.
* For ordinary on-disk stores, `{:wal? true}` enables the local DJW1 journal
  with strict per-commit fsync. Recovery verifies frame checksums, contiguous
  sequence numbers and the applied marker. Named journaled databases require
  ASCII names. The journal has one process owner. Use
  `(d/txlog-watermarks (d/datalog-kv conn))` to inspect it.
* `d/open-kv` supports named databases, ordered scalar keys, EDN values,
  prepared reads, atomic updates and bounded scans in both directions.
  Its catalog and value encodings differ from Jolt's KV codec. Use a fresh
  directory for KV and standalone search indexes.

## Loopback service

The [server](../../src/datalevin/server.jank) binds to `127.0.0.1` and
requires an authorization file. Keep the file private and outside the
store directory. The following example grants one account read and write
access to a single Datalog database. Replace the password before use.

```clojure
{"analyst" {:password "replace-this"
            :stores {"sales" {:type :datalog :allow #{:read :write}}}}}
```

```sh
script/jank run-main datalevin.server -- ./stores 8898 ./users.edn
```

In another jank process, pass a loopback URI to the same API. Percent-encode
reserved characters in the user name and password. Use `:type :kv` for
named key-value stores and connect with `d/open-kv`.

```clojure
(d/with-conn [c (d/get-conn "dtlv://analyst:replace-this@127.0.0.1:8898/sales" schema)]
  (d/transact! c [{:db/id 1 :customer/name "Jo"}])
  (d/with-db c (fn [db] (d/q '[:find ?name :where [?e :customer/name ?name]] db))))
```

The [client](../../src/javelin/remote_client.jank) exchanges ordinary JLT1
EDN frames of up to 16 MiB. Credentials travel in clear text. Use the
service only on a trusted local machine. `d/db` refreshes a view from
the server. `@c` returns the last fetched view or transaction report's
snapshot. A session retains up to 1,024 snapshots and 128 prepared queries.
Closing a session invalidates its views. Ordinary on-disk Datalog stores
record entity history and retired index keys. The server still materializes
the current database in memory. Binary pages and asynchronous remote writes
are unsupported.

## Column storage

Use typed cardinality-one attributes for the bulk path. Strings, longs,
positive references, doubles and pairs of longs have canonical encodings.
A new V2 snapshot selects 32-bit or 64-bit widths per eligible column.
The reader also accepts V1. These commands convert an existing big-endian
fact stream and tab-delimited schema, then prepare optional reference indexes.

```sh
script/jank-import facts.bin schema.tsv ./columns
script/jank-prepare-ref-index ./columns
```

Use a new destination directory. Add `--force-wide` to the import command
for 64-bit values. The optional `jank-ref-index/*.refs` files use jank's own
sorted posting format. Opening a snapshot without them works. Missing,
stale or corrupt posting files fall back to rebuilding postings in memory.

```clojure
;; Export an ordinary snapshot to a new column directory.
(d/export-columns! (d/db conn) "./columns")

(let [db (d/open-column-db "./columns")]
  (try
    (d/q '[:find (min ?n) :where [?e :customer/name ?n]] db)
    (finally (d/close-db db))))

;; Read the imported groups and subsequent commits at one revision.
(d/with-transactional-columns "./typed-store"
  (fn [db]
    (d/q '[:find (min ?n) :where [?e :customer/name ?n]] db)))
```

`d/with-transactional-columns` opens a read-only transaction. Realize all
results on the calling thread inside its callback. The
[IMDb JOB benchmark](../../benchmarks/JOB-bench/results/2026-12-12-jank-simd/README.md)
reads an unchanged base, so it borrows every column directly.

After ordinary writes, the reader loads the latest records for changed
entities and compares them with the imported columns. It can patch private
copies of affected columns and pools up to 64 MiB per read. Larger changes,
sparse extensions and values outside the typed encoding can use a merged
scan through the general evaluator. The budget covers native copies only.
Replacement records, query results and working memory are additional.
Ordinary connections still materialize entity and attribute maps in memory.

An open connection can commit while the callback reads its original
snapshot. If a write needs a larger DLMDB mapping, it returns
`MDB_MAP_FULL` while the reader holds the old mapping. Retry the write
after the callback returns. In-memory stores have a fixed capacity.
Choose `:mapsize` in MiB when opening them.

To admit a column directory, use `(d/fill-transactional-columns! conn path n)`
with the exact fact count and matching schema. Multiple admissions require
disjoint attributes and no intervening regular writes. Alternatively, bind
`d/*transactional-column-fill*` to `true` around `d/fill-db` to build and
admit a temporary snapshot from datoms. Journaled writes reject binary
column admission.

## Implementation and limits

| Area | Code and behavior |
| --- | --- |
| Import | [Canonical producer](../../src/javelin/ingest.jank) and [two-pass importer](../../src/javelin/columns.jank) write checked files in a staging directory, then publish without overwriting an existing snapshot. |
| Column access | [Mapped columns](../../src/javelin/column_source.jank) and [transactional groups](../../src/javelin/transactional_columns.jank) expose probes, scans, postings and cardinality estimates. |
| Datalog | The [general evaluator](../../src/javelin/query.jank) handles input bindings, rules, expressions, joins, aggregates, ordering, windows, pull and projected counts. The [tree planner](../../src/javelin/query/semijoin.jank) recognizes eligible minimum queries by structure. [Semijoin reduction](../../src/javelin/query/reduce_tree.jank) prunes candidates in both directions and computes minima without producing the full join. |
| Search | [Datalog search](../../src/javelin/search.jank) evaluates documents and text against the snapshot and uses exact float32 squared L2 for vectors. The [standalone lexical engine](../../src/javelin/search/lexical.jank) persists term postings in named KV databases. |
| Data operations | [Transactions](../../src/javelin/transaction.jank), [pull](../../src/javelin/pull.jank), [document operations](../../src/javelin/idoc.jank) and [text ranking](../../src/javelin/search/ranked_text.jank) run directly in jank. |
| Native interop | [DLMDB](../../src/javelin/lmdb.jank), [file mapping](../../src/javelin/columns/io.jank) and [journal I/O](../../src/javelin/wal_file.jank) use jank's C and C++ interop. The small raw adapters expose platform constants, errno and atomic publication. |

Javelin does not support group commit, disk spilling or the USearch
accelerator. The planner uses the general evaluator for shapes outside
its optimized subset. Very large joins on that path can require substantial
memory.

The move to `javelin.*` keeps the previous jank build's DLMDB keys, journal
filename and `datajolt.search.v1/` table prefix so existing stores reopen
without renaming anything. The AVE encoding and ordinary record reader
also support Jolt v2 data. Full migration between runtimes and concurrent
writes from different runtimes remain unverified. Use a copy of existing
stores for compatibility checks.

## Tests

```sh
script/test-jank
```

The suite uses temporary stores and ephemeral loopback sockets. A C++17
compiler builds the [reference importer](../../test/reference/columns/import.cpp)
to check jank's V2 output byte for byte. The suite runs all 113 JOB queries
on small [fixtures](../../test/reference/job/fixtures.edn) and compares the
results with [saved JVM answers](../../test/reference/job/expected.edn).
The default run needs neither a JVM nor an IMDb download.

To regenerate those answers, point `--jvm-root` at a compiled Datalevin
checkout with the JOB query registry. The bundled answers came from
revision `cf77b26e`. Use a fresh file for `--corpus`.

```sh
python3 test/jank/job.py --jvm-root ../datalevin --corpus target/jank/fixture.edn --oracle-only
script/test-jank --job-corpus target/jank/fixture.edn
```

For the full IMDb snapshot and the five-engine charts, see the
[benchmark guide](../../benchmarks/JOB-bench/README.md).
