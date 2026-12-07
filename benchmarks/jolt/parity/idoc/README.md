# Jolt IDoc parity

Across the six four-worker remote configurations, Jolt `885f1481` took **163.94 s**, down from 360.62 s at `ec6262e8`. The saved JVM `fc56446e` took 123.08 s. The full rerun covers all 24 configurations and separate client/server memory sampling. [Remote revision journal and full matrix](results/2026-12-07-remote-workers/README.md)

Jolt `ec6262e8` completed all 12 embedded configurations in 143.12 s and all 12 remote configurations in 515.21 s. The saved JVM `fc56446e` took 59.95 and 658.07 s respectively. The posting changes and five matched Jolt comparisons are documented with the complete matrix. [December 7 IDoc results](results/2026-12-07-postings/README.md)

The embedded store supports EDN maps and vectors on cardinality-one
`:db.type/idoc` attributes. The original
`[(idoc-match $ :mem/doc ?q nil) [[?e _ _]]]` query returns all matching entity
IDs. The relation can also bind the matched attribute and document. Public
`d/entity` exposes the stored document. `:db.fn/patchIdoc` updates document data
and postings in the same write transaction.

Current snapshots use native scalar postings. Each posting retains the paths
where that typed value appears. Equality and the original wildcard and array
queries can establish matches from postings without reading documents.
Numeric ranges on fixed paths have their own bounded native range keys, with
strict endpoint checks. Oversized keys and multi-condition map patterns
receive document verification. For recent immutable snapshots, the server
can reuse postings for unchanged entities and recheck the changed documents
at the requested revision. Readers use the saved document values directly
when the bounded history cannot cover the revision or schema.

## Five query shapes and reopen

The shared original probe uses nested equality, one-segment and recursive
wildcards, array membership, and a strict numeric range. It patches the nested
language and score, reopens, and checks old hits are gone and new hits remain.
The additional Jolt probe checks that the five ID-only queries perform no
entity fetches, path false positives are excluded, oversized scalar fallback
works, invalid patches roll back, stale snapshots stay stable, and retracted
documents disappear after reopening.

```sh
export DATALEVIN_DLMDB_LIBRARY=/path/to/libdlmdb
python3 benchmarks/jolt/parity/idoc/run.py \
  --jvm-root /path/to/upstream-fc56446e \
  --jvm-cp /path/to/jvm-classpath.txt \
  --jolt /path/to/jolt-v0.8.33
```

The original pre-support probe remains available as
[historical observations](observations.ednl). [Input document](fixture.edn)

## Seeded original traces

`trace-jvm.clj` invokes the unmodified original generator, schedule/digest
functions, query reference, patch functions and strict-WAL Datalevin handlers
from pinned JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. It compares the
complete JVM query ID sets, point reads and post-mutation documents with the
original independent reference, and writes one expected value per scheduled
operation. Jolt executes the same stream through public APIs, checks complete
results, and validates every final document plus the original verification
queries after close/reopen.

The default command uses the upstream 10,000 documents, 1,000 warmup operations
and 10,000 measured-phase operations per A/C/F workload, seed 42, and
`:idoc-ratio 30`. The labels are schedule phases. This replay is a correctness
check and does not compare latency.

```sh
python3 benchmarks/jolt/parity/idoc/trace.py \
  --jvm-root /path/to/upstream-fc56446e \
  --jvm-cp /path/to/jvm-classpath-with-idoc-bench-dependencies.txt \
  --jolt /path/to/jolt-v0.8.33 \
  --output /path/to/fresh-capture
```

The capture directory contains raw operations and reference rows, exact
dataset and schedule digests, final documents, closed/reopened query
expectations and per-workload comparison summaries.

The full replay matched all **33,000** operations, including **7,736** complete
query ID sets, 12,640 point reads, 4,189 updates and 8,435 read-modify-writes.
After reopening, it matched 30,000 final documents and 60 verification queries.
[Per-workload reports](full-trace-summary.edn) · [Capture hashes and revisions](full-verified.json)

## Original embedded driver and WAL

Native Jolt `c5bd90aa27b314e59fb75e9206112811485ae466` and JVM Datalevin
`fc56446e29e0384e4ce5e373c29b6c524c263255` passed all **12 embedded cells** of the original driver. A, C and F used 10,000 input documents, 1,000 warmup operations and 10,000 measured operations at seed 42. Both one and four workers ran under both strict and relaxed WAL. Each engine started a separate process for warmup and measurement in every cell, for 48 process captures in total. Original `validate-pass-pair` and the focused cross-engine checker passed for each pair, including dataset and schedule digests, operation and shape counts, final point/mutation controls, and 20 indexed query checks per cell. The captures include native index diagnostics and host timings. Other benchmark jobs shared the host.

Run `driver.py --jvm-root PATH --jvm-cp FILE --jolt PATH --output NEW_DIRECTORY --jolt-revision SHA --threads 1 4` with the original IDoc benchmark classpath, Jolt v0.8.33 and `DATALEVIN_DLMDB_LIBRARY`. The two original durability profiles are also covered by independent crash/reopen controls. The separate server matrix is recorded below. SQLite and MongoDB are separate comparison implementations. [Raw captures and twelve comparison results](embedded-captures.tar.gz) · [Per-file hashes](embedded-captures.json) · [Cross-engine checker](check_driver.clj)

## Separate native and original JVM servers

Native Jolt `336d40d18ac4eee09e81651c29fad28fb0bfd2c2` and original JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` passed all **12 remote cells** on separate native and JVM servers. This includes A, C and F, one and four workers and both strict and relaxed WAL. All 48 client process reports cover the original 10,000 documents, 1,000 warmup operations and 10,000 measured operations at seed 42. Every configuration and operation schedule, dataset digest, sample count and original correctness check agreed across engines and independent passes. Each pass verified three point-read controls, two mutations and 20 indexed queries. Native diagnostics exposed the server-side IDoc trace counters, while the original remote JVM returned an empty trace map. Per-cell report timings and throughput are preserved. The remote run did not measure separate peak RSS. [All 48 reports and checked pairs](remote-full-captures.tar.gz) · [First strict-A control](remote-strict-1-a.edn)

Run the entire 12-cell matrix with the same original client code. Each engine gets its own loopback server process and each workload pass gets a new database. The native server configures WAL by database prefix. The original JVM server configures the upstream Datalog WAL defaults for its process. Each output directory can resume completed passes. Use a fresh directory for measurements at a different source revision.

```sh
python3 benchmarks/jolt/parity/idoc/remote.py --jolt "$JOLT" --source "$JOLT_TREE" \
  --revision 336d40d18ac4eee09e81651c29fad28fb0bfd2c2 --output "$OUT/jolt"
python3 benchmarks/jolt/parity/idoc/remote.py --jvm-cp "$JVM_CP_FILE" --source "$JVM_TREE" \
  --revision fc56446e29e0384e4ce5e373c29b6c524c263255 --output "$OUT/jvm"
java -cp "$IDOC_CLASSPATH" clojure.main benchmarks/jolt/parity/idoc/compare-remote.clj \
  "$OUT/jolt" "$OUT/jvm" 336d40d18ac4eee09e81651c29fad28fb0bfd2c2 \
  fc56446e29e0384e4ce5e373c29b6c524c263255 "$OUT/checked.edn"
```

## Saved full-workload timings

Each cell measures 10,000 operations on 10,000 documents after 1,000 warmup operations at seed 42. The elapsed times below come from the retained measurement report for each cell, excluding database setup and warmup. Embedded Jolt used `c5bd90aa`, remote Jolt used `336d40d1`, and the original JVM used `fc56446e`. Both engines produced the same operation schedule and passed the original checks. The shared host was running other jobs. [Embedded captures](embedded-captures.tar.gz) · [Remote captures](remote-full-captures.tar.gz)

| WAL | Workers | Workload | Embedded Jolt (s) | Embedded JVM (s) | Remote Jolt (s) | Remote JVM (s) |
|---|---:|---|---:|---:|---:|---:|
| relaxed | 1 | A | 33.587 | 5.945 | 173.998 | 79.073 |
| relaxed | 1 | C | 30.835 | 5.244 | 159.043 | 60.208 |
| relaxed | 1 | F | 42.601 | 11.062 | 158.935 | 61.817 |
| relaxed | 4 | A | 32.772 | 3.732 | 116.218 | 11.523 |
| relaxed | 4 | C | 24.850 | 1.244 | 106.444 | 7.066 |
| relaxed | 4 | F | 44.077 | 6.183 | 141.946 | 30.717 |
| strict | 1 | A | 26.592 | 6.210 | 270.823 | 167.561 |
| strict | 1 | C | 25.222 | 3.221 | 151.172 | 68.041 |
| strict | 1 | F | 33.622 | 6.791 | 253.640 | 98.293 |
| strict | 4 | A | 33.026 | 2.446 | 267.231 | 26.512 |
| strict | 4 | C | 26.395 | 1.038 | 151.349 | 15.207 |
| strict | 4 | F | 34.731 | 6.828 | 217.731 | 32.054 |
| **All 12 cells** | | | **388.311** | **59.947** | **2,168.531** | **658.073** |
The sums give equal work per configuration, 120,000 measured operations per engine and deployment. The JVM completed all 12 configurations faster in each deployment. Jolt took **6.48×** as long embedded and **3.30×** as long over a separate server.
