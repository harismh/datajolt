# Count the STATS-CEB bindings on an immutable Jolt store

**Jolt `26048467677f1a92821d3dff8c06b78f57db9d57` verified all 146 published counts** on the full 1,029,842-row, 4,945,922-fact dataset. All 146 were nonzero; their sum was 51,990,639,331. Binding 58 alone counted 17,849,233,970 distinct entity tuples. On the independent 24-row, 123-fact fixture, all 146 counted cardinalities matched the public materialized relations from JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`, including 55 empty bindings. These are untimed correctness results. [Recorded per-binding counts](verification.json)

The original upstream translator produces eight TSVs, table metadata and 146 Datalog binding forms. The native importer writes a V2 immutable snapshot. Open it with `datalevin.jolt.columns/open-db` and pass the unchanged query to `datalevin.core/count-query`. The JVM comparison uses upstream Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` and its `execute/count-plan*` implementation. The replay prints the latest commit affecting the Jolt sources and marks a dirty worktree. [Original verifier](../../stats-ceb/src/datalevin_stats_ceb/verify.clj) · [Earlier public relation oracle](../parity/stats/README.md)

```sh
src/native/build /tmp/stats-build
python3 benchmarks/jolt/stats/import.py /path/to/prepared /tmp/stats-snapshot --converter /tmp/stats-build/import
export DATALEVIN_JOLT_COLUMNS_LIBRARY=/tmp/stats-build/libdtlv_columns.dylib  # Linux uses .so
export DATALEVIN_DLMDB_LIBRARY=/path/to/libdlmdb.dylib
export JOLT=/path/to/jolt-v0.8.33
python3 benchmarks/jolt/stats/check.py /path/to/prepared /tmp/stats-snapshot
```

To recreate the 24-row fixture, run `python3 benchmarks/jolt/parity/stats/prepare_fixture.py /path/to/pinned/stats_CEB.sql /tmp/fixture.edn --prepared /tmp/stats-prepared-fixture`. Import that prepared directory into its own fresh snapshot and pass `--fixture` to compare each count against the cardinality of its independently recorded JVM relation. The following checks execute a small separate JVM oracle for nulls, dangling/shared references, duplicate join support, signed predicates and a Cartesian product. A four-way skewed Jolt fixture has a closed-form count greater than 2³¹. Both engines run through a REPL.

```sh
python3 benchmarks/jolt/stats/edge_cases.py \
  --upstream /path/to/original-fc56446e --jvm-cp /path/to/jvm.cp \
  --converter /tmp/stats-build/import
```

The count operator supports positive cardinality-one numeric/reference triples, factor-local integer comparisons, and a relation projecting exactly the joined entity variables. It constructs a join forest that keeps every shared variable connected, computes per-key multiplicities from leaves to roots, and multiplies independent components. Wildcards enforce presence. Queries without that forest, partial/scalar projections and other query sections are rejected. Working memory for the hash tables scales with distinct separator keys. The count path has no spill budget. Overflow is reported only when the surviving final count exceeds signed 64-bit range, including when an overflowing partial group is discarded by a later join.

The full count fixture and the JVM relation fixture both come from upstream `prepare.py`. Absolute entity IDs exceed 32 bits. Missing scalar values have no datom. A foreign-key value may be present in the absence of a target row: equality between foreign-key values can still join, whereas a pattern demanding the target's primary-key fact also requires the target to exist. Counts use signed 64-bit integers and retain distinct full entity assignments; the source timestamps have already been translated to integer seconds. Results are counts, with no projected result tuples allocated. The original JVM transactional APIs for `datom`, `fill-db`, and three-argument `create-conn` have their own parity card, JOLT-47. [Storage format and limits](loader.md)

JOLT-34 covers storage, JOLT-35 the operator and JOLT-36 differential verification. JOLT-37 records full-data timing and memory for Jolt `26048467677f` and JVM `fc56446e29e0`. The other benchmark gaps are on JOLT-38 through JOLT-48. [Time, memory and per-binding results](../parity/stats/full/README.md) · [Branch board](../../../doc/jolt/board.json) · [Benchmark inventory](../parity/README.md)
