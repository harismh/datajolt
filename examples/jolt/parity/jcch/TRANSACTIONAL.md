# Transactional SF1 analytical replay

Jolt v0.8.33 source revision `f10c61d568ca665ce84422c924455a95bc80f5bc`.
The Datom constructors, the query generators and the comparison runner use
JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255`. JCC-H evaluates
both original parameter streams on the same skew SF1 data. DSB uses
SF1 seed 42 and the published 480-answer fixture.

| Gate | JCC-H | DSB |
| --- | ---: | ---: |
| Committed table revisions | 8 | 24 |
| Reopened facts | 123,370,115 | 139,693,211 |
| Closed `data.mdb` bytes | 1,953,988,608 | 1,187,495,936 |
| Admission wall seconds | 21.60 | 14.38 |
| Admission maximum RSS bytes | 2,601,172,992 | 1,247,313,920 |
| Reopen and query wall seconds | 112.10 | 92.80 |
| Reopen and query maximum RSS bytes | 3,334,963,200 | 1,108,475,904 |

The JCC-H capture uses the original pinned JVM table reader and row-to-Datom
constructor with every declared attribute. The DSB capture intercepts the
original JVM loader's public `fill-db` input at each of its 24 calls. In both
suites the Jolt driver consumes those captured Datoms, with the original
schema, through public `d/fill-db` once per table. The file-backed source
avoids constructing an intermediate heap of boxed facts. Capture time is
outside the admission measurements. Each Jolt admission asserts its
cumulative fact count. Fresh processes reopen the stores with `d/get-conn`
and execute public `d/q` within `d/with-db`, with whole-entity enumeration
instrumented to fail.

The native representation supports cardinality-one signed 64-bit longs and
references, 64-bit doubles, UTF-8 strings and derived two-field tuples of
long/ref columns. Entity IDs and references are positive signed 64-bit integers
and remain wide for these fixtures. The canonical wire writes both tuple
components as signed big-endian 64-bit values. Admission checks the derived
source fields and detects duplicates on declared unique keys. A targeted key
lookup scans its typed column and checks revision overlays. Query clauses
directly accessing tuple values fall back to the ordinary Datalog evaluator.

Mutation replays use separate APFS clones of the full DLMDB stores. JCC-H
changes a line number and checks both owners of its derived key before and
after the write. DSB changes an item ID string. Both compare pinned old reads,
the committed revision, prepared queries, old reads after closing the
connection, and a fresh reopen. The smaller JCC-H regression also rejects
malformed tuple input, missing derived values, duplicate base keys and a
conflicting transaction, then verifies the subsequent valid mutation.

## Replay

Run the exporters and form generators in the pinned JVM checkout, with the
original benchmark source directories on the JVM classpath. Pass the
arguments below to the corresponding scripts via `clojure.main`.

- `jcch/export-transactional.clj SKEW_SF1 CANONICAL`
- `jcch/forms.clj NORMAL_SF1 SKEW_SF1 FORMS.edn`
- `dsb/export-transactional.clj DSB_SF1 CANONICAL`
- `dsb/manifest.clj DSB_SF1 benchmarks/tpcds-bench/test/data/sf1-seed42-answers.edn FORMS.edn`

Build the native importer and dylib with
`examples/jolt/parity/transactional-job/build.sh BUILD_DIR`. The measured
build used Apple Clang 21 on ARM64 macOS, with `-std=c++20 -O3` on the
importer and `-std=c++20 -O3 -DDTLV_TRANSACTIONAL -dynamiclib` on the
query library. The existing DLMDB dylib was linked without modifying it.

From `examples/jolt`, set `DATALEVIN_DLMDB_LIBRARY`,
`DATALEVIN_JOLT_COLUMNS_LIBRARY` and `DATALEVIN_JOLT_COLUMN_IMPORTER` to
the absolute native paths. Run these commands for each suite, using a
directory from the corresponding export.

```sh
jolt -M parity/"$suite"/transactional.clj seed "$canonical" "$store"
jolt -M parity/"$suite"/transactional.clj verify "$canonical" "$forms" "$store" "$output"
```

JCC-H uses a result directory for `output`. Invoke
`jcch/verify-jolt.clj OUTPUT SQLITE_AND_JVM_RECEIPTS COMPARISON.edn` in the
pinned JVM checkout to compare all results with the original tied-limit
comparator. DSB writes a single EDN-lines output containing all expected and
observed rows. For mutation, invoke `jcch/transactional.clj mutate CANONICAL
COPY_OF_STORE` or `dsb/transactional.clj mutate COPY_OF_STORE`.

The dense per-column representation bounds the EID span by its mapped
value area and presence bitmap. Isolated widely separated IDs within one
attribute should use the existing sparse backend. Tuple-key mutation and
ownership checks use linear typed-column probes, so the fixture establishes
bounded memory and correct ownership, with no claim of sublinear key lookup.
The physical load and process measurements include host I/O and concurrent
system activity. They are verification receipts.

[DSB rows](../dsb/transactional-rows.ednl) ·
[DSB table counts](../dsb/transactional-tables.ednl) ·
[JCC-H table counts](transactional-tables.ednl) ·
[Native build and form digests](transactional-build.txt)
[JCC-H rows](transactional-rows.ednl.gz) ·
[JCC-H comparison and SQL limit boundaries](transactional-comparison.edn)
