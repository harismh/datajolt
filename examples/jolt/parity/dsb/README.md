# DSB SF1 query parity in native Jolt

Public `d/q` on the immutable mapped snapshot matched all **480** published
SQL answers. The run used the original 15 templates, all 32 generated
parameter streams, SF1, seed 42, and data kit revision
`ec9a156ceee923db1114cbe388f6183b53d49787`. The pinned JVM compiler supply
was Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` with its declared
JSqlParser 4.9. The first stream also passed in a real Jolt v0.8.33 REPL.

[All 480 returned rows and their published expectations](sf1-seed42-observed.ednl) ·
[Table load counts](sf1-seed42-counts.edn)

The exporter uses the upstream schema reader, query translator, exact entity
and reference encoding, and streaming row parser. It wrote the original
query attributes and dimension primary keys, 139,693,211 facts across
24 tables. Empty source fields are absent facts. The immutable column store
preserves signed longs, double bits, strings, and the original wide entity
IDs and references. The 2.2 GiB canonical wire file produced a 1.1 GiB mapped
snapshot. The replay applies the original null-sentinel and projection-base
handling, then compares numbers by normalized decimal value and trims trailing
string padding as in the upstream comparator.

The native plan uses sparse join domains, with the existing narrow postings
path retained when applicable. Shared string keys compare mapped contents.
For cyclic joins or filters spanning entity groups, the minimum test searches
for a complete witness. This path makes no transactional-load claim. The
published answer fixture is the full-corpus oracle.

## Reproduce

Generate the original fixture with `benchmarks/tpcds-bench/scripts/generate.sh`
from the pinned upstream source. Set the classpath to the compiled pinned JVM
checkout plus `benchmarks/tpcds-bench/src` and JSqlParser 4.9.

```sh
java -cp "$DSB_JVM_CLASSPATH" clojure.main examples/jolt/parity/dsb/manifest.clj \
  "$DSB_PREPARED" "$PINNED_UPSTREAM/benchmarks/tpcds-bench/test/data/sf1-seed42-answers.edn" DSB-forms.edn
java -cp "$DSB_JVM_CLASSPATH" clojure.main examples/jolt/parity/dsb/export.clj \
  "$DSB_PREPARED" DSB-forms.edn DSB-canonical
examples/jolt/full/build /tmp/dsb-native-build
/tmp/dsb-native-build/import DSB-canonical/facts.bin DSB-canonical/schema.tsv DSB-v2
```

Launch Jolt from `examples/jolt` with `DATALEVIN_DLMDB_LIBRARY` and
`DATALEVIN_JOLT_COLUMNS_LIBRARY` set to the built libraries. Pass absolute
input and output paths:

```sh
jolt parity/dsb/replay.clj /path/to/DSB-forms.edn /path/to/DSB-v2 /path/to/observed.ednl
```

The driver writes every raw row and status, and exits unsuccessfully if
any binding raises or differs from the published answer.

The Jolt-native SQL compiler also recompiles all 480 original `.sql` files
from the raw generated workload. Its normalized Datalog forms and their
projection/null/filter metadata match the pinned JVM compiler for all 480
cases. The public `d/q` replay against the reopened transactional store
matched all 480 published rows; the machine-readable results are in
[sf1-seed42-compiled-observed.ednl](sf1-seed42-compiled-observed.ednl).

To compile the original SQL files inside Jolt and verify them with public
`d/q` against a transactional database:

```sh
jolt parity/dsb/verify-compiler.clj "$DSB_PREPARED" DSB-forms.edn "$DSB_DB" compiled-observed.ednl
```

`DSB-forms.edn` is produced by the pinned JVM `manifest.clj` step above and
contains the published answers and independent JVM compilation oracle; the
Jolt process reads the original SQL files from `DSB_PREPARED` and compiles
them itself. The verified run used Jolt v0.8.33 and compiler source commit
`b37e15163b6198e45a2ecd7a98ad614e50351477`.

The original native loader also completed all 24 SF1 raw tables. A fresh process verified all 139,693,211 facts, and every serialized column matched the original JVM-fed native store. [Native raw admission and reproduction](RAW.md)
