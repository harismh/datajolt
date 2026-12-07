# Access-path parity

The replay uses all five original Access Path query forms and the original
fixture generator from Datalevin JVM
`fc56446e29e0384e4ce5e373c29b6c524c263255`. The full run uses the benchmark's
default 20,000 entities, 10,000 source window, 16 dimensions, seed 42, batches
of 500, 64 metadata tags, every tenth entity kept and a root limit of 10.
The JVM export invokes both original query modes against its native store.
The Jolt driver recreates the same entities, closes the writer, and opens
the native DLMDB store before invoking public `d/q` in both modes.

The AVE, full-text, and vector comparisons cover every row of both ordered
windows. Scores and distances use absolute tolerances of 1e-12 and 1e-6
respectively. Jolt's exhaustive text scorer sums TF-IDF contributions directly,
and the JVM WAND evaluator can round intermediate bounds differently.
An unordered window must contain ten distinct members of the corresponding
complete original JVM relation. The separate JVM verifier evaluates each
unlimited query and checks both Jolt windows and both original JVM windows
against its rows.

## Run

From the built pinned JVM checkout, append
`benchmarks/access-path-bench/src` and the `clojure.tools.cli` JAR to the
project's JVM classpath. The commands below assume that classpath is in
`JVM_CP` and that `access` is the absolute path to this directory.

```sh
fixture=$(mktemp -d)
java --enable-native-access=ALL-UNNAMED -cp "$JVM_CP" clojure.main \
  "$access/export.clj" 20000 10000 "$fixture"
```

From this checkout's `benchmarks/jolt` directory, with the DLMDB and USearch
libraries built locally, set `DATALEVIN_DLMDB_LIBRARY` and
`DATALEVIN_USEARCH_LIBRARY` to their absolute paths. Set `JOLT` to the Jolt
v0.8.33 executable.

```sh
export DATALEVIN_ACCESS_FIXTURE="$fixture"
printf '%s\n' '(load-file "parity/access/replay.clj")' | "$JOLT"
export DATALEVIN_ACCESS_TEST_ROOT=$(mktemp -d)
printf '%s\n' '(load-file "parity/access/test-access.clj")' \
  '(load-file "test/ranked-text.clj")' | "$JOLT"
```

The REPL checks must emit `ACCESS-PATH-VERIFIED 5`,
`ACCESS-SNAPSHOTS-VERIFIED`, and `RANKED-TEXT-VERIFIED`. The first driver
writes raw rows, actual selected plans and counts to
`$fixture/jolt-results.ednl`. Set `DATALEVIN_ACCESS_REUSE=1` for a replay
that reopens an already imported fixture.

From the pinned JVM checkout run the complete-window membership check.

```sh
java --enable-native-access=ALL-UNNAMED -cp "$JVM_CP" clojure.main \
  "$access/verify-windows.clj" "$fixture"
```

## Access behavior

- AVE uses a DLMDB reverse cursor with an inclusive numeric upper bound and
  consumes the complete boundary score group before applying secondary sort
  keys. The unordered constant control uses a forward bounded AVE cursor.
- IDoc stops inside the exact posting prefix once the suffix has produced
  enough distinct rows. Overflow and unsupported document forms use the
  ordinary evaluator.
- Full-text maintains per-attribute term postings and rank metadata in the
  same DLMDB write transaction as the text datom. Ranking seeks only query
  terms, consumes their postings in fixed-size pages, and retains a bounded
  heap per relevance tier. The rank work covers the logical source window.
  Adaptive execution stops source filters and relational expansion after
  proving that the remaining scores cannot enter the root window.
- Native vector search uses a float32 Euclidean USearch index built on the
  first query of an immutable snapshot and cached as a bounded serialized
  graph. Every native search result belongs to that graph's source-local
  top window. The root evaluator stops downstream after the complete
  distance boundary. Without a library path, an exact squared-L2 scan
  supplies the source window. The latter is a separate implementation and
  was not used for the native ANN parity claim.
- `d/explain {}` identifies the eligible source and mode. The raw
  `:source-candidates` metric counts tuples sent to the relational suffix.
  It excludes physical term-posting work and the single ranked lookahead
  that proves the ordered stopping condition. Source-filter counters
  include that lookahead.
- The source forms covered here use a single attribute, default English
  analysis, Datalog text references with optional scores, Euclidean
  float32 vectors with optional distances, and exact-literal IDoc indexing.
  This gate covers the original five access workloads. Its single pair of
  diagnostic timings includes cold vector graph construction in the first
  pair member and does not measure the original repeated timing sweep.
