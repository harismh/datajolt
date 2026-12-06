# Transactional loader checkpoint

This replay exercises local DLMDB connections and the public Datalevin loader.
The immutable columns importer has a separate execution path.

- Public API checks use a fresh persistent connection and genuine DLMDB
  anonymous-memory connections. Checks cover datom construction and access,
  initial disjoint stores, typed instant round trips, entity/ref zero,
  `fill-db` additions and retractions, rollback on a throwing input tail,
  closed schema/options, immutable before/after views, and close/reopen. They
  also cover open schema inference, string tempid remapping and mixed explicit
  and automatic IDs, and outgoing/incoming `retractEntity` facts and reports.
- All 21 original tiny OpenRuleBench tasks load through the original backend
  constructor and data conversion definitions in Jolt. The pinned JVM
  generates the original task inputs, executes the original backend, and
  captures the complete base relation for each task. Jolt checks every fact
  and loads the original ref/cardinality-many schemas. [Observed counts and
  input digests](orb-observed.edn)
- The original STATS `schema`, `row-datoms`, and `load-tables!` definitions
  load the translated 24-row fixture through public `fill-db`. Jolt verifies
  all eight exact row counts and the 123-fact total after close/reopen.
  [Fixture counts](stats-observed.edn)
- A deterministic prefix of the **original** eight prepared STATS tables has
  10,001 badges and 32 rows from each other table. It crosses the original
  loader's 10,000-row batch boundary. Counts were verified before close and
  after reopening, with 10,225 rows and 31,148 facts.
  [Original-prefix counts](stats-prefix-observed.edn)

## Run

Use a Jolt v0.8.33 executable, the built DLMDB library, the compiled pinned
JVM checkout `fc56446e29e0384e4ce5e373c29b6c524c263255` and its classpath.
Point `STATS_PREPARED` at the tiny prepared directory with `tables.json` and
the eight TSVs, or build the original prefix:

```sh
python3 examples/jolt/parity/loader/stats-prefix.py ORIGINAL_PREPARED_DIR FRESH_PREFIX_DIR
env JOLT=/path/to/jolt DATALEVIN_DLMDB_LIBRARY=/path/to/libdlmdb \
  PINNED_JVM=/path/to/pinned-checkout JVM_CP_FILE=/path/to/classpath.txt \
  STATS_PREPARED=FRESH_PREFIX_DIR OUTPUT=/path/to/captures \
  examples/jolt/parity/loader/replay.sh
```

The verification enters a real Jolt REPL and requires success markers for
each check. It reads the selected upstream loader forms directly from the
pinned files and prepares only the manifest encoding at the harness boundary.

## Remaining workload checks

The transactional path retains materialized entity and AVE maps for normal
writes, and it caches the identity map across load batches. `fill-db` makes
one transaction from the caller's input. The original STATS caller limits
each batch to 10,000 rows. The full corpus has 1,029,842 rows and 4,945,922
facts. The bounded prefix produced a 7,110,656-byte DLMDB data file and macOS
reported 401,408,000 bytes peak RSS for import and reopen in one Jolt process.
The full original STATS input subsequently passed on Jolt `12c7e8aa21d20959a61c46bdf5a38e3658bc5e4d` with the original loader definitions at JVM revision `fc56446e29e0384e4ce5e373c29b6c524c263255`. Across all eight tables, 1,029,842 rows and 4,945,922 datoms survived close and reopen. The store occupied 1,391,476,736 bytes. The single correctness run used 5,446,238,208 bytes maximum resident memory and took 141.18 seconds including reopen. A native write that exhausts the map now retries after doubling it when there are no active scoped readers. Use the full prepared TSV directory as `STATS_PREPARED` in the command above to repeat this check. The 146 full count queries also have independent immutable-store evidence. [Full transactional receipt](stats-full-observed.edn) · [Full immutable count comparison](../stats/full/README.md)

## Full transactional STATS counts

Jolt `b5a417e2675c1a05e005b8d4f806c53135baac96` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` matched all 146 published counts across 58 join shapes. Each runtime loaded all eight original TSVs into a fresh transactional database, verified the counts and closed it. Separate processes then reopened those databases and matched all 146 counts again. The Jolt store reopened at revision 108. The largest answer was 17,849,233,970. [Per-binding counts and timings](stats-transactional-counts.edn) · [Reopen driver](stats-counts-reopen.cljc)

| Stage | Jolt seconds | Jolt peak RSS bytes | JVM seconds | JVM peak RSS bytes |
| --- | ---: | ---: | ---: | ---: |
| Fresh loader and original verifier, whole process | 233.94 | 2,740,142,080 | 38.33 | 2,658,467,840 |
| Reopen and verify, whole process | 97.94 | 3,370,844,160 | 28.03 | 2,730,213,376 |
| Sum of 146 count calls after reopen | 58.72 | — | 15.43 | — |

The native counter reads indexed long and reference facts from the active transaction and groups matching join keys. It reads sparse columns without allocating space for missing entity IDs. The regression checks cover a retained revision after a write, a hypothetical database, entity zero, cardinality-many projection, and transactional column storage. The full immutable corpus and its overflow checks also passed against the new library. Other benchmark suites shared the host during measurement. Both processes ran with default memory settings. [Run the original verifier](../../../../benchmarks/stats-ceb/README.md) · [Snapshot regression](../../stats/transactional_count.clj)

## Original benchmark admission

Jolt supports anonymous and persisted databases, transaction-scoped IDs, typed instants and declared cardinality. The public loader regression covers successful WAL-enabled writes, an invalid WAL option, other invalid database options, batch rollback, retained snapshots and a separate reopen. `analyze` records the snapshot's attribute counts. [Public regression](api.clj) · [Shared WAL recovery checks](../kv/README.md)

The original JVM Datalevin reference for each following comparison is `fc56446e29e0384e4ce5e373c29b6c524c263255`. Each receipt names the native Datalevin revision used for its load and reads.

| Original native admission | Verified boundary |
|---|---|
| [LDBC SF1](../ldbc/SPARSE-LOADER.md) | 18 typed streams, 55,085,334 input Datoms, 55,076,359 unique EAVs on reopen, sampled entity equality and retained-view mutation. |
| [DataScript](../datascript/README.md) | Five original creation/write modes on the same 20,000-person input, including all 100,000 triples in each populated snapshot. |
| [Math](../rules/math-original/README.md) | All 1,837,904 JSON-derived Datoms in each original query store and seven complete reference relations. |
| [OpenRuleBench](../rules/original/FULL.md) | All 42 original in-memory inputs loaded and independently verified twice per runtime. |
| [Transactional IMDb JOB](../transactional-job/README.md) | Public ingestion from 21 original tables and 277,878,454 facts, with all 113 queries verified after separate-process reopens. |
| [DSB SF1](../dsb/RAW.md) and [JCC-H SF1](../jcch/RAW.md) | Raw native source loading, independent persisted column fingerprints and original query results. |
