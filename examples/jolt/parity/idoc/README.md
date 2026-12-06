# IDoc workload parity investigation

This folder contains a tiny independent probe of the original `benchmarks/idoc-bench` behavior against pinned Datalevin JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` and the live Jolt public API. It uses fresh database directories, one document, and no benchmark timing.

## Original runner inventory

The runner in `benchmarks/idoc-bench/src/idoc_bench/core.clj` creates `:db.type/idoc` attribute `:mem/doc` in domain `"memory"`. It generates a deterministic vector of records with `java.util.Random(seed)`, IDs `1..records`, then independently generates warmup and operation schedules from the same seed. Each operation carries a schedule index. A workload's base weights are A `{read 50, update 50}`, C `{read 100}`, or F `{rmw 100}`; positive `--idoc` appends that query weight to the base selector.

Each generated document includes nested profile and stats maps, a string-keyed facts map, memory fields, a tag vector and an events vector. Every event includes timestamp, kind, tags, nested entity name and score. Update patches set `[:stats :score]` and `[:stats :last_seen]`; RMW reads the current document, adds `0.01` to score, and sets last-seen.

The operation/API matrix is:

| Operation | Datalevin API | Behavior |
| --- | --- | --- |
| `:read` | `(d/entity (d/db conn) id)` | Point read `:mem/doc` |
| `:update` | `d/transact!` with `:db.fn/patchIdoc` and `:set` paths | Write new stats score and last-seen |
| `:rmw` | entity read, then `:db.fn/patchIdoc` | Increment current score and write last-seen |
| `:idoc` | `d/q` plus `idoc-match` | Return matching entity IDs |

The query generator covers five cases: nested `:profile/:lang` equality; strict numeric range over `:stats/:score`; one-segment wildcard over values in `:facts`; arbitrary-depth wildcard for `:events/*/:entity/:name`; and array membership at `:events/:tags`. The verification oracle independently samples up to eight documents, takes up to three distinct values per shape, adds missing sentinels, checks range boundaries, verifies point reads, performs update and RMW checks, and compares complete query ID sets. The repository's runner tests additionally cover seeded schedule repeatability, strict range bounds, latency summaries, option validation, projected IDs, and warmup/measurement pairing.

These are benchmark workload APIs and verification cases, not evidence that arbitrary EDN map serialization alone gives a database IDoc index.

## Replay

Use the pinned upstream checkout and its prepared JVM classpath file. Classpath entries are interpreted relative to the upstream checkout. Set `JOLT` and `DATALEVIN_DLMDB_LIBRARY` for the local Jolt executable/native library as needed:

```sh
python3 examples/jolt/parity/idoc/run.py \
  --jvm-root /path/to/upstream-fc56446e \
  --jvm-cp /path/to/prepared/jvm.cp \
  --jolt /path/to/jolt-v0.8.33
```

The harness uses separate fresh paths for Jolt and JVM. `jvm.clj` stores a populated nested document, asserts nonempty results for nested equality, one-segment wildcard, deep wildcard, array membership and range queries, patches nested language and score, closes the connection, reopens the persisted database, and asserts the old index hits disappeared while the new ones appear.

[Shared input document](fixture.edn) · [Raw observed values](observations.ednl)

## Observed result

Pinned JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` passed all five initial queries with result `#{1}`. After patch and close/reopen, the old language and score queries returned `#{}`, and new values returned `#{1}`; the entity read returned the patched nested document.

Jolt v0.8.33's `datalevin.core` rejects `:db.type/idoc` during schema validation with `Unsupported attribute schema`. A separate ordinary `:db.type/string` attribute transaction carrying a nested map fails with `Unknown attribute or invalid value`; it is not accepted as a successful ordinary map write and does not silently establish indexed-document support. A standalone `pr-str`/`clojure.edn/read-string` round trip of the same nested Clojure value succeeds, which demonstrates only data serialization. The live Jolt REPL independently returned the same IDoc schema rejection. No Jolt IDoc query or patch/index behavior can run through the public API until IDoc schema/value support exists.
