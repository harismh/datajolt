# Full IMDb JOB on Jolt

All 113 unchanged Datalevin JOB forms returned the same rows as a separate JVM run on the May 2013 IMDb dataset. There were 108 nonempty relations and five empty relations. This run used Jolt v0.8.33 on a 14-core Apple M4 Pro with 24 GiB of RAM running macOS 27.0.1 with Apple clang 21.0.0. The shared Datalog parser and benchmark query registry descend from upstream commit `fc56446e29e0384e4ce5e373c29b6c524c263255`. [Upstream benchmark](https://github.com/datalevin/datalevin/tree/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/JOB-bench)

The [full query-by-query Jolt versus upstream JVM comparison](compare/README.md) records all 113 results from both engines, individual timings, win counts and the scoped transactional fixture check.

The [mixed-width and bounded-candidate comparison](results/2026-12-06/mixed-width/README.md) reports the subsequent 8.107-second retained suite, all 339 result checks per build, and memory limits.

The Linux runs compare the frozen Jolt baseline, mixed-width Jolt and upstream JVM with guest file-cache pages charged to each engine's 2 GiB or 4 GiB budget. [Memory-limited JOB results](limits/README.md)

## Selective immutable joins

A new process ran all 113 original public `d/q` calls three times on the same 277,878,454-fact snapshot for each build. Every pass matched the independently generated JVM rows: 108 nonempty relations and five empty. The old and new series used the same query order, arm64 host and Jolt v0.8.33. OS pages could be warm from earlier runs. [Per-query timings for both builds](results/2026-12-06/native-perf.csv)

| Sum of 113 public queries | First pass | Retained 1 | Retained 2 | Retained mean |
| --- | ---: | ---: | ---: | ---: |
| Baseline `f18aec83` | 27.756509 s | 27.722808 s | 27.816769 s | 27.769789 s |
| Selective joins | 11.414656 s | 9.973023 s | 9.960037 s | 9.966530 s |

All 113 query means improved. The retained total improved **2.79×**. Query 6a fell from 501.84 to 16.10 ms, 6c from 501.13 to 4.22 ms, 20b from 1,321.31 to 266.25 ms and 26b from 806.97 to 26.60 ms. The optimized Jolt child process used 32.305 s wall time for startup, open, all three passes, validation and output, with peak RSS of 4,252,696,576 bytes. This includes resident mapped pages. A candidate that moved the bitmap origin to its first populated word took 10.19 s retained and was discarded.

The baseline first pass across 6a's operators visited a 4,167,491-row person-name extent and a 36,244,344-row cast extent to retain two names and six cast rows. The engine now prioritizes groups with small known join domains. A bound entity can be addressed directly. A small reference domain can first skip 1,024-row blocks using their reference minima and maxima. For scattered values, an in-memory directory maps low reference bits to 16-bit row offsets within a 65,536-row tile. The evaluator rechecks the actual reference, presence and remaining query conditions on every candidate. Dense or optional references retain scan fallbacks. Validated percent-only LIKE patterns search ordered literal segments; a single-character wildcard uses the existing code-point matcher.

The directory and ranges belong to the open immutable snapshot and contain no predicate results. Without a sidecar directory, both are built in memory on first use. With `DATALEVIN_JOLT_REF_INDEX_DIR`, validated per-column range summaries can also be reused after reopen; the range summaries for this corpus total about 2.44 MiB across 17 structures. The 256 MiB cap covers directory arrays; zone arrays are additional. A separate instrumented pass in the recorded query order allocated 238,905,954 bytes for eight directories and 2,866,448 bytes for 17 sets of block ranges. Building these took 0.235 s and 0.415 s respectively inside the queries that first requested them. The choice of which indexes exist and their build costs can change with query order.

The replay commands below also reproduce this benchmark. For the baseline use a checkout and library built from `f18aec83`, then use a separate process and output prefix for the optimized build. Both read the existing immutable snapshot. The [mapped-filter experiment](mapped-filter/README.md) records the separate native-region migration decision.

## Earlier full-corpus measurements

| Sum of 113 public `d/q` calls | Warm-up | First retained pass | Second retained pass | Retained mean |
| --- | ---: | ---: | ---: | ---: |
| Jolt with immutable native columns | 27.878 s | 27.851 s | 27.802 s | 27.827 s |
| Upstream JVM on DLMDB, same host and data | 24.878 s | 24.563 s | 30.606 s | 27.584 s |

Jolt’s two retained totals fall within the two JVM observations. Each timer starts before parsing the original form and stops when its rows return. The oracle comparison, startup, data loading, and snapshot open/close are outside the timers. One Jolt process runs the three passes against the same mapping with no query-result cache. All 113 freshly generated JVM results also match the original upstream test assertions. The two earlier JVM control passes used sampling seeds 397 and 396 with the result cache disabled and the plan cache cleared per query. Host page caches were warm. These timings cover the read-only benchmark. The [per-query data](results/2026-12-06/timings.csv) and [independently regenerated JVM rows](results/2026-12-06/jvm-rows.edn) are included.

## What executed

The little-endian snapshot format stores entity-offset arrays, presence bitmaps, and UTF-8 value bytes. The importer read all **277,878,454** facts from the canonical 21-table stream. It wrote an immutable 81-attribute snapshot of **4,796,402,795 bytes** in **12.77 s** across two passes over the pre-existing binary stream. The separate raw-CSV extraction pass took 110.70 s and reproduced the canonical binary stream and schema byte for byte. The mutable port uses DLMDB and has its own independently verified [113-query fixture](../README.md#imdb-join-order-benchmark-coverage).

Public `datalevin.core/q` dispatches on the supplied snapshot. For an immutable column snapshot, Jolt parses and validates the Datalog and lowers its patterns, scalar conditions, function bindings and aggregates. The project's C++17 library evaluates this plan directly over memory-mapped columns. It groups patterns that bind the same entity, applies literal and predicate filters, and repeatedly intersects the sets of values on shared join variables. On an acyclic join, the surviving rows have full witnesses. On a cyclic join, the executor verifies a complete consistent binding before accepting each minimum. Each output column computes its own minimum. The runner passes the original form and native database to `d/q`. It reads the saved JVM rows separately to check the answer.

The bulk format supports one value per entity and attribute for strings, signed 64-bit integers and positive entity references. Presence bitmaps distinguish missing values from stored numeric values. Values are addressed by entity offset within each attribute, which suits the dense table-local ID ranges in this dataset. Shared joins support 32-bit entity IDs and references. The reader handles relational, ungrouped `min` and the JOB nullable `sql-min` projection, constant-attribute entity patterns, same-entity predicate inputs and the scalar `get-else` used by the benchmark. Use the ordinary DLMDB port for updates, cardinality-many attributes, and the wider general-purpose query shapes described in the port guide.

## Reproduce

From the repository root, compile the JVM classes once with `clojure -T:build compile-java`. Use the Jolt and DLMDB setup in the [port guide](../README.md#start-a-repl). The examples below assume `JOLT` is an absolute executable path and `WORK` is a writable directory with space for the raw CSVs, binary stream, bulk snapshot, and JVM store.

Build the native operators in a separate output directory. Set the library path printed by the build script for the Jolt process.

```sh
export JOLT=/absolute/path/to/jolt
export DATALEVIN_DLMDB_LIBRARY=/absolute/path/to/libdlmdb.dylib
export WORK="$(mktemp -d)"
export DATALEVIN_JOLT_COLUMNS_LIBRARY="$(examples/jolt/full/build "$WORK/build")"
```

Extract the 21 CSVs from the May 2013 [CWI IMDb archive](https://event.cwi.nl/da/job/imdb.tgz). The tested archive's SHA-256 is `25f9d893c54f903366e0c263f88db0d429dbc2b159d4987ebc1e203242a7e988`. The exporter evaluates upstream's table mappings to produce a typed fact stream and attribute manifest. An existing canonical stream can be passed directly to the next step.

```sh
python3 examples/jolt/full/extract.py /absolute/path/to/the/21-csvs "$WORK/input"
```

The verified binary stream is 5,991,691,152 bytes with SHA-256 `dafe600fad3b950bcdfc22a0d514df03d81fdbe7e592df76ed547e51cfa5b52c`. The attribute manifest must correspond to the same stream. To check the original CSV mappings and wire encoding on a tiny 21-table input, run `python3 examples/jolt/full/extract.py --self-test`.

```sh
(
  cd examples/jolt
  "$JOLT" run full/schema.clj "$WORK/input/schema.edn" "$WORK/schema.tsv"
)
"$WORK/build/import" "$WORK/input/facts.bin" "$WORK/schema.tsv" "$WORK/imdb-columns"
```

Prepare a separate upstream JVM database with `clj -Xdb` from the benchmark project, using the 21 CSVs in its `data/` directory and a fresh `db/` destination. The oracle script accepts its absolute database path. It loads the actual query registry, resolves its vars, and executes every unmodified query in the JVM. If classes are compiled in another checkout, pass `--jvm-root PATH`; `--jvm-cp FILE` can supply saved output from `clojure -Spath -M:dev` in that checkout.

```sh
python3 examples/jolt/full/oracle.py /absolute/path/to/populated/jvm-db \
  "$WORK/queries.edn" "$WORK/expected.edn"
(
  cd examples/jolt
  "$JOLT" run full/run.clj "$WORK/imdb-columns" "$WORK/queries.edn" \
    "$WORK/expected.edn" "$WORK/job" --series
)
```

The series writes `job-warm.csv`, `job-1.csv` and `job-2.csv`. A mismatch stops the run before the corresponding CSV row is recorded. For a single pass, give a new CSV filename and omit `--series`. Append query symbols such as `q-1a q-17e` to select a subset for debugging.

In a Jolt REPL started from `examples/jolt`, query the immutable snapshot directly. This path requires the snapshot and query form only.

```clojure
(require '[datalevin.core :as d] '[datalevin.jolt.columns :as columns])
(with-open [db (columns/open-db "/absolute/path/to/imdb-columns")]
  (d/q '[:find (min ?name) :where [?e :company-type/kind ?name]] db))
;; (["distributors"])
```

### Optional persistent reference directories

Reference-to-row bucket directories and per-column min/max range summaries can be kept in a separate sidecar directory. Set `DATALEVIN_JOLT_REF_INDEX_DIR` before starting Jolt. The query path creates a directory only when a reference semijoin selects one and creates a range summary when a selected column needs block pruning; source columns and DLMDB files remain read-only. Sidecars include the column name and dimensions plus a snapshot identity (or stable source-file identity), payload bounds, and integrity checks. They are written through unique temporary files and atomic rename. On reopen, Jolt maps and validates matching data. A stale or damaged sidecar falls back to building the optional accelerator from the source column. If a borrowed source has no trustworthy identity, summaries remain process-local. Concurrent builders publish atomically, and readers use read-only mappings.

Newly prepared `.rdi2` files checksum groups of 64 posting buckets and 4 KiB of row IDs at a time. A lookup validates its selected ranges before publishing any matches. Existing `.rdi` files remain readable with their tile checksums. The preparation tool reports disk bytes for both formats.

For an immutable columns directory, prepare the eligible indexes explicitly:

```sh
examples/jolt/full/prepare-ref-index "$WORK/imdb-columns" "$WORK/imdb-ref-index"
DATALEVIN_JOLT_REF_INDEX_DIR="$WORK/imdb-ref-index" \
  "$JOLT" repl
```

For transactional databases, run the normal checked public `d/q` warm pass once with `DATALEVIN_JOLT_REF_INDEX_DIR` set. Indexes and range summaries are created lazily for columns selected by the workload. A later process on the same database and revision reuses those files; a new revision or a replaced database receives a distinct identity and builds its own sidecars when needed. Keeping the sidecar path stable is necessary for reuse. Remove old revision files when no readers need them. To explore a memory-oriented candidate-buffer setting without changing the default, set `DATALEVIN_JOLT_CANDIDATE_BYTES=1048576` alongside the index directory.

If `DATALEVIN_JOLT_REF_INDEX_DIR` is unset, the existing in-memory accelerator and scan fallback are unchanged.

Run `python3 examples/jolt/full/test_bulk.py` for a small independent cross-check. It rebuilds the native code and compares 21 queries against the ordinary Jolt DLMDB evaluator, including a cycle whose pairwise support admits a false witness, disconnected joins, UTF-16 minima, duplicate input rejection, malformed storage, and close/reopen ownership. A second 385,345-fact fixture checks 20 reordered public queries over clustered and scattered references, hash-bucket collisions, holes and tile boundaries.

### Optional ordered minima

Set `DATALEVIN_JOLT_ORDERED_MIN_DIR` to a writable directory and open a Jolt REPL in `examples/jolt`. Prepare the files once on the typed store’s immutable revision.

```clojure
(load-file "full/prepare-ordered-min.clj")
(prepare-ordered-min/prepare! "/path/to/store")
```

Subsequent public queries using that directory can visit values in order and stop when each requested minimum has a complete join witness. The preparation records up to 256 scalar rows per eligible attribute plus exact reverse postings. `DATALEVIN_JOLT_ORDERED_MIN_REVERSE_BYTES` sets a total reverse-posting byte budget during preparation. Use a fresh directory for each preparation policy. A reader uses ordinary reduction when its requested files, ordering guarantees or witness budget do not suffice. [Preparation cost and workload results](../../../benchmarks/JOB-bench/results/2026-12-07-job-batched-ordered/README.md)

## Jolt native regions for fact decoding and candidate filtering

To inspect a bounded buffer of canonical fact records directly in Jolt, use the [big-endian fact decoder](FACT-DECODE.md). Its static region reads numeric fields from a managed byte array. An in-memory scan of the first 128 exported IMDb records measured 7.263 ms for the region and 13.658 ms for an equivalent hinted Jolt loop, taking the median of five warmed samples of 500 passes. Each sample decoded 128,000 entity/length fields and produced checksum 44,862,000. String construction, file access and snapshot writes were outside this measurement.

Board card JOLT-20 records a microbenchmark of the membership and compaction step in `Plan::filter`. Each sample made 32 passes over 32,768 permuted IDs. Every implementation retained the same 11,264 IDs in order on each pass, with checksum 184,534,016.

| Implementation on macOS arm64 | Median of five warmed samples |
| --- | ---: |
| Ordinary Jolt with hinted arrays, REPL / release build | 30.883 ms / 30.284 ms |
| Jolt static native region, REPL JIT / linked release build | 1.057 ms / 1.098 ms |
| Clang `-O3` with the port's C++ `Bits::has` | 0.398 ms |

The Jolt loop used a packed byte mask and a preallocated long array. C++ used its existing unsigned 64-bit word mask. Both started with runtime-owned buffers. The immutable query API crosses FFI once per query and its C++ columns point directly at mapped files. The current operator stays in C++. Reconsider the boundary if a Jolt operator already owns the input batches or if a full query improves after charging buffer transfers and snapshot ownership. [Jolt native regions](https://jolt-lang.net/docs/native-regions.html) · [Jolt numeric performance](https://jolt-lang.net/docs/numeric-performance.html)
