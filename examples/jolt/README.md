# Embedded Datalevin on Jolt

Jolt loads a sibling `src/datalevin/core.jolt` for local database access. The JVM loads its existing `core.clj`. Both run the upstream Datalog parser from `parser.cljc`, whose reader conditional selects the parser's utility functions. The project in this directory puts the shared source on the classpath without resolving Datalevin's JVM-only Maven dependencies. [Jolt source precedence](https://jolt-lang.net/docs/cljc-interop.html#file_precedence_jolt_over_clj_over_cljc)

## Start a REPL

This port was exercised with Jolt v0.8.33 on macOS arm64 and DLMDB 1.1.0. Install the Jolt release for your platform. Set `DATALEVIN_DLMDB_LIBRARY` to the absolute path of the shared library, or put the library on the platform's dynamic-loader search path. The tested DLMDB revision is `32c59dd6e8eae08a7dd17ed8c2f0fa0a022bbec5`. [Jolt releases](https://github.com/jolt-lang/jolt/releases/tag/v0.8.33) · [DLMDB sources](https://github.com/datalevin/dlmdb/tree/32c59dd6e8eae08a7dd17ed8c2f0fa0a022bbec5)

To build that library on macOS in a temporary directory:

```sh
build_dir=$(mktemp -d)
git clone https://github.com/datalevin/dlmdb.git "$build_dir/dlmdb"
git -C "$build_dir/dlmdb" checkout --detach 32c59dd6e8eae08a7dd17ed8c2f0fa0a022bbec5
src_dir="$build_dir/dlmdb/libraries/liblmdb"
cc -O2 -fPIC -pthread -dynamiclib "$src_dir/mdb.c" "$src_dir/midl.c" -o "$build_dir/libdlmdb.dylib"
export DATALEVIN_DLMDB_LIBRARY="$build_dir/libdlmdb.dylib"
cd examples/jolt
jolt
```

```clojure
(require '[datalevin.core :as d])
(def schema {:customer/name {:db/valueType :db.type/string}
             :sale/customer {:db/valueType :db.type/ref}})
(with-open [c (d/create-conn "sales.db" schema)]
  (d/transact! c [{:db/id -1 :customer/name "Jo"}
                  {:db/id -2 :sale/customer -1}]))
(with-open [c (d/get-conn "sales.db")]
  (d/q '[:find ?name :where [?sale :sale/customer ?customer]
                            [?customer :customer/name ?name]]
       (d/db c)))
;; => #{["Jo"]}
```

## Database behavior and scope

- The public entry points include `create-conn`, `get-conn`, `close`, `closed?`, `db` (also `@conn`), `transact!`, `q`, `datoms`, `index-range` and `count-datoms`. A connection owns one native directory handle. `get-conn` reuses an open connection in the process. `create-conn` reports duplicate opens. Closing is idempotent.
- Declare attribute types explicitly. This milestone accepts strings, booleans, EDN-round-trippable keywords, signed longs and entity references with cardinality one or many. Transactions accept entity maps, `:db/add` and `:db/retract`. Positive IDs and transaction-local negative tempids can refer forward. Cardinality-one `:db.unique/identity` attributes support entity-map and vector-form upserts. Transaction lookup refs of the form `[unique-attribute value]` can identify an entity or supply a reference value. An entity map’s lookup-ref ID resolves against the starting database. Ref-valued lookups also see identities asserted by earlier forms in the same transaction. Multiple identities resolving to different existing entities reject the entire transaction. The report includes before/after views, resolved tempids and changed facts. Unsupported schema declarations and transaction forms raise errors.
- A write transaction reads the committed revision and ID allocator, writes the changed entities and commits atomically. With an identity schema it builds an ownership map from the starting entities once per transaction, then updates it as each assertion or retraction runs. An exception aborts the native transaction. Repeating a committed add produces no duplicate fact. Each `db` is an immutable snapshot. A connection captures the DLMDB read revision when you ask for a view. Reading that view after an external writer commits still returns its original data. Asking for a new view observes the newer revision.
- Query execution accepts positive EAV patterns with joins, constants, scalar `:in` arguments after the default source, wildcards and repeated variables. Relational, tuple, scalar and collection find shapes accept projected variables or ungrouped single-argument MIN aggregates. Each MIN column tracks its own value while the join enumerates matching bindings. Comparisons, membership and SQL-style LIKE filters can refer to scalar inputs and variables bound by patterns anywhere in the conjunction. Nested Boolean expressions, multiargument comparisons, `missing?` and scalar `get-else` bindings cover the upstream JOB workload. The qualified JOB `sql-min` aggregate skips its declared null sentinel. Ordered comparisons cover same-type values and numbers. On a cold view, the executor prioritizes bound entity or attribute/value probes and can join them in a single native read transaction. When an in-memory index is available it uses candidate counts to order the remaining patterns.
- The Jolt v2 physical format stores a versioned header, schema, revision, ID allocator and per-entity UTF-8 EDN records and an ordered attribute/value index in DLMDB. Opening a v1 Jolt store builds the index in one transaction. For current views, native `:ave` point reads and inclusive `index-range` scans seek with DLMDB cursors. Oversized keys, closed connections and superseded snapshots use the immutable in-memory index. Cross-attribute iteration follows this port’s attribute order. The datoms exposed here are maps with `:e`, `:a` and `:v` keys. This format is specific to this port. Use a separate directory for JVM or SBCL stores. The current environment mapping is 256 MiB. One read transaction can remain pinned per connection to preserve a returned view. Replacing a still-native snapshot or closing its connection materializes that revision in memory before releasing its reader. Broad scans and oversized-key fallbacks can also materialize a snapshot. Long-lived readers retain older DLMDB pages. Transaction reports carry materialized views.
- Query patterns containing lookup-ref literals, `:db.unique/value`, arbitrary data types, nested entity expansion, rules, pull, the JVM spill layer, HA and the remote API are outside this subset. The JOB section describes the transactional DLMDB fixture and the separate read-only bulk measurements.

## Verify

Prepared transactional `like` and `not-like` with several literal segments search those segments in order. An ASCII-literal pattern containing the single-character wildcard `_` can use a static Jolt native region that advances by one Unicode code point. Dynamic patterns retain the managed matcher. The original JOB forms contain 23 multi-segment occurrences across 17 queries, and none contain `_`.

The matcher probe checks the prepared paths against the original matcher, then exercises public queries after closing and reopening the database. To measure the matcher in a REPL from this directory, run `(load-file "test/native_like.clj")` followed by `(native-like/timing)`. On the tested arm64 host, five warmed samples of 7,000 evaluations gave the following medians. The native column includes UTF-8 conversion for every input string. The measurements exclude query execution.

| Pattern | Original matcher | Prepared matcher | Native region control |
| --- | ---: | ---: | ---: |
| `%Downey%Robert%` | 3.173 ms | 0.422 ms using string segments | 2.272 ms |
| `%Downey%Rober_%` | 3.211 ms | 2.353 ms using the native region | 2.299 ms |

From the repository root run `script/test-jolt`. Set `JOLT` to an absolute executable path if needed. Each run uses fresh directories. One process commits the 17-sale dataset in batches, exits, and a second reopens it and compares the 2026 join with `test/sales17.edn`. That fixture came from a separate JVM reopen on Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255`. The transaction checks cover rollback/retry, ownership, replacement and retraction, unresolved tempids, Unicode, embedded NULs and snapshot isolation. A second-process writer also checks that the original connection sees newly committed state while its existing snapshot stays readable. Run `python3 examples/jolt/test/compare-parity.py` in a JVM checkout with compiled Java classes to compare mixed transactions and queries on both hosts; `--jvm-root` can point at a separate prepared checkout.

Use `(d/with-db conn (fn [view] (d/q query view)))` for a short-lived transactional Jolt read. The callback sees a single revision, including across concurrent commits. On return or exception Jolt releases its read transaction without copying every entity. Query and entity access on an escaped view raises an error. Nested calls own distinct readers. Closing the connection while a scope is active raises an error and leaves it open. Explicitly requesting every entity still reads them. The ordinary `d/db` view continues to preserve old revisions after replacement or close.

The cold cursor fixture uses 512 facts in 511 entity records. It counts native operations from reopening the store through the first query. Reopen reads the header and opens one DBI; capturing the view reads the header again. The join reads one matching AVE entry, one boundary entry and one entity by key. Replacing that view or closing its still-native successor each reads 511 entity records to preserve the old view. The fixture counts visited records. End-to-end throughput remains unmeasured.

The public index-order fixture covers the boundary between BMP and supplementary Unicode characters, including existing immutable views after another write. To replay the JVM controls from a fresh checkout with a JDK supporting Java 21 class files and the Clojure CLI:

```sh
clojure -T:build compile-java
python3 examples/jolt/test/compare-parity.py
python3 examples/jolt/test/compare-parity.py --case examples/jolt/test/index_order.clj
python3 examples/jolt/test/compare-parity.py --case examples/jolt/test/predicates.clj
python3 examples/jolt/test/compare-parity.py --case examples/jolt/test/identity.clj
```

## IMDb Join Order Benchmark coverage

Run `python3 examples/jolt/test/job.py` from the repository root after compiling the JVM classes above. It accepts the same `--jvm-root` and `--jvm-cp` overrides as the other parity checks. The probe loads the upstream benchmark namespace on the JVM and resolves every entry in its published query registry to its value. It passes those values and the JVM parser’s normalized trees to a native Jolt REPL. The comparison checks each query name, find projection, input binding, ordered clause, node type, variable, constant and function symbol. The benchmark definition file has Git blob `ac3596dedac728d62de7012af61608f12aeb8b55`. [Upstream JOB definitions](https://github.com/datalevin/datalevin/blob/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/JOB-bench/src/datalevin_bench/core.clj#L562)

| Jolt v0.8.33 result | Coverage |
| --- | ---: |
| Query parser trees matching JVM Datalevin | 113 / 113 |
| Parsed patterns, predicates and function bindings | 1,700 / 404 / 1 |
| Parsed aggregate projections | 282 `min`, 1 `datalevin-bench.core/sql-min` |
| Original queries matching JVM on the empty transactional DLMDB database | 113 / 113 |
| Original queries matching JVM after reopening the populated transactional DLMDB fixture | 113 / 113 |
| Original queries matching an independent full JVM run on the immutable native bulk store | 113 / 113 |

The transactional fixture has 74 entities and 165 facts. Twenty-six queries return nonempty rows, including nested Boolean, LIKE, membership and missing-value cases. On one database, query 1a returns `[["(co-production)" "Zulu" 2012]]`. On a separate reopened database with no qualifying year, it returns `[["(co-production)" "Only Null Year" nil]]`. The tests also check independent multi-column minima and the U+E000/U+10000 ordering boundary.

The full IMDb run imports 277,878,454 canonical facts into a read-only column snapshot. Jolt parses the original queries and lowers them to native filtering, semijoin and aggregate operators through the same public `datalevin.core/q`. The C++ library executes those operators directly over the snapshot. Each result is compared with a separate JVM execution after the native query timer stops. See the [full-data replay, measurements and execution limits](full/README.md).

For STATS-CEB, Jolt `26048467677f` bulk-loads the original eight prepared tables into an immutable column store. `datalevin.core/count-query` counts the joined row assignments without materializing their tuples. The full benchmark checks all 146 published cardinalities against JVM Datalevin `fc56446e29e0` and records elapsed time and resident memory. Benchmark tables identify each runtime by its Datalevin source commit, with the full SHAs in the captures. [Full STATS-CEB comparison](parity/stats/full/README.md)

**Previous MIN checkpoint, December 6, 2026.** Commit `0f134068` matched 15 original queries on empty and reopened 84-fact fixtures. The other 98 first rejected unsupported predicates.

**Previous checkpoint, December 6, 2026.** At commit `303930b6`, both hosts parsed all 113 originals and Jolt executed zero unchanged forms on the original 12-fact fixture. Fifteen reached unsupported aggregate projection and 98 first rejected a predicate. The seven original WHERE clauses in 2a returned Alpha and Zulu under a variable projection. That result predates native MIN support.

## Work board

From any checkout of the branch, `script/jolt-board list` shows ownership and status, and `script/jolt-board ready` shows cards whose dependencies were accepted. Each card defines its write paths and acceptance criteria. Proposed work stays in the backlog until the coordinator selects it with `script/jolt-board queue ID`. The JSON catalog lives alongside this guide. Updates are locked across processes and replaced atomically.

```sh
script/jolt-board ready sol
script/jolt-board show JOLT-4
script/jolt-board dispatch sol
script/jolt-board dispatch luna
```

Each dispatch command claims an eligible card and launches `codex exec` using the explicit Sol or Luna model recorded in the board. For concurrent dispatch run the commands in separate terminals. When coordinating inside an existing Codex team, `dispatch ROLE --handoff` claims the card and prints the model and prompt for delivery to that actual subagent. A worker already launched by the host can claim its own initial assignment with `claim ID ROLE`. Workers submit with `complete ID ROLE --path FILE --check COMMAND --result OBSERVATION`, repeating `--path` for each file. The coordinator independently verifies the result and runs `accept ID --check OBSERVATION` to release dependent cards. `release ID ROLE` returns an interrupted active card to the queue. If a CLI worker exits before submitting, the dispatcher releases its own outstanding claim. A submitted card or a newer claim survives the previous worker’s exit. Run `python3 examples/jolt/test/board.py` to verify this recovery in a temporary board.
