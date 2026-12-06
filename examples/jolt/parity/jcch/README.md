# JCC-H full-data reference

On the eight scale-factor-1 tables, JVM Datalevin `fc56446e29e0` matched SQLite on all 22 normal and all 22 skew parameter cases. Both streams used the same 6,000,000 lineitems and 1,500,000 orders. The generator was `ldbc/dbgen.JCC-H` at `370e8b3d5d6b15e6c52f020d3bb0ca9d0856ddc3` with query seed 42. Jolt comparison is tracked on JOLT-45. [Per-query results and table integrity checks](sf1-seed42.edn)

The original checker verifies row order and multiplicity, allows its specified tolerances for monetary aggregates and checks eligible ties at a query's row limit. The SQLite captures retain all eligible rows. The JVM captures retain the results returned by each original Datalog query. [Upstream checker](https://github.com/datalevin/datalevin/blob/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/tpch-bench/src/datalevin_tpch/verify.clj)

## Reproduce the reference

Run these commands from `benchmarks/tpch-bench` in the compiled JVM checkout at `fc56446e29e0384e4ce5e373c29b6c524c263255`. Set `capture` to the absolute path of [reference.clj](reference.clj) from the Jolt checkout. [Upstream setup](https://github.com/datalevin/datalevin/tree/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/tpch-bench)

```sh
work=$(mktemp -d)
export TPCH_WORKLOAD=jcch JCCH_SEED=42
export DBGEN_DIR="$work/generator" TPCH_DATA_DIR="$work/skew"
JCCH_QUERY_MODE=skew scripts/generate-data.sh 1
TPCH_DATA_DIR="$work/normal" JCCH_QUERY_MODE=normal scripts/generate-queries.sh 1
clojure -X:datalevin-db :dir "\"$work/jvm-db\""
clojure -X:sqlite-db :path "\"$work/reference.sqlite\""
clojure -M:dev "$capture" "$work/jvm-db" "$work/reference.sqlite" \
  "$work/normal" "$work/skew" "$work/answers"
```

The capture reopens both stores, checks all eight table counts and foreign references, and writes 88 EDN result files plus `comparison.edn`. To use a live JVM REPL, load the capture file and call `datalevin-jolt.jcch-reference/capture!` with the same five paths. The normal and skew parameter files have SHA-256 digests `09dd18c82ca9fad54a5ac58fb80be0c2aec7fd415fb153a4f34c0ba7115862c6` and `63dab24fe3b391de7bb4e7e34a6b54dcfe6e1c9a337acf757e3cc6ae1fae9c18`, respectively.

## Native Jolt replay

Jolt v0.8.33 executed the original 22 public Datalog queries for each parameter
stream against the same SF1 data in an immutable V2 snapshot. All **44** results
passed the original comparator against both unlimited SQLite answers and the
pinned JVM captures. The comparator reports the exact counts and eligible tied
rows at each limit boundary, with the original per-column numeric tolerances.

[Complete native results, EDN lines compressed with gzip](native-rows.ednl.gz) ·
[Comparator counts and tie checks](native-comparison.edn) ·
[Native table counts](native-counts.edn) · [Entity layout](native-layout.edn)

The native importer uses the original streaming table reader, entity layout
and row-datom construction. It exported 51 referenced attrs and 101,870,055
facts across eight tables. The original .tbl corpus was 1.1 GiB, the
canonical wire input 1.9 GiB, and the immutable snapshot 1.3 GiB. Query
execution maps the typed columns and joins their candidate row sets. It reduces
joined witnesses into aggregate output and maintains Datalog's projection
basis and `:with` multiplicity. It evaluates nested subqueries on the same
immutable source and binds their returned relations. Correlated anti-joins
index their eligible inner rows by shared keys and run residual predicates
before rejecting a witness. Final rows, bound subquery relations and key
lookups can materialize. These results cover immutable native execution.

Use the pinned JVM classpath and benchmark sources to export the forms and
data. Supply absolute paths. The answers directory comes from
`reference.clj` above.

```sh
java -cp "$JCCH_JVM_CLASSPATH" clojure.main forms.clj "$normal" "$skew" forms.edn
java -cp "$JCCH_JVM_CLASSPATH" clojure.main export.clj "$skew" forms.edn canonical
/path/to/native-import canonical/facts.bin canonical/schema.tsv snapshot
```

Build the native importer and reader with `examples/jolt/full/build`. Start Jolt
from `examples/jolt` with `DATALEVIN_DLMDB_LIBRARY` and
`DATALEVIN_JOLT_COLUMNS_LIBRARY` set to the built libraries.

```sh
jolt parity/jcch/replay.clj /path/to/forms.edn /path/to/snapshot /path/to/native-results
java -cp "$JCCH_JVM_CLASSPATH" clojure.main /path/to/verify-jolt.clj \
  /path/to/native-results "$answers" /path/to/comparison.edn
```
