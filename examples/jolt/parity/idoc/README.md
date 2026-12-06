# Jolt IDoc parity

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
receive document verification. Stale and closed immutable snapshots evaluate
the same predicate over the saved document values.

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
python3 examples/jolt/parity/idoc/run.py \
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
python3 examples/jolt/parity/idoc/trace.py \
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

## Durability and scope

The JVM runs the original strict-WAL handlers. Jolt uses synchronous DLMDB
commits with `:wal? false`. The Jolt connection layer explicitly rejects
`:wal? true` and its durability profile options. The original strict- and
relaxed-WAL benchmark modes still require shared Jolt WAL support, so this
replay does not claim equivalent WAL durability or multi-threaded throughput.
The Jolt document query entry point here requires an attribute, the default
source, EDN documents, and the map or numeric-range predicates exercised by
the original workload.
