# LDBC SNB Interactive read parity

## Full SF1 constructors and JVM query reference

All 18 original CSV constructors emitted exactly **55,085,334 typed Datoms** on Jolt `95f3aef137e1517a1ec5d5bb84c68cbcb8a8e7ca` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. Both produced the same 1,101,094,093 bytes, SHA-256 `3521510a1e6e1fcf246117fbabfcb79be0b66195bf5498f6dfab7e5b90c9be8c`. An earlier independent extraction produced the same bytes. The stream includes repeated input facts. The reference database contains 55,076,359 distinct facts.

The source was the Graph Data Council's SF1 Parquet archive converted to the original loader's merged pipe-CSV layout. The archive was 158,791,738 bytes with SHA-256 `77664b2a221fb10aa60da9db99b1f8dd1064a5c89ec447c109ec352585bebfa9`. Jolt used the original date parsers with the Jolt time provider at `e8940a9dd19391fedc85149f74f91d6850940ada`. The comparison encodes instants as signed epoch milliseconds, strings as length-prefixed UTF-8 and IDs as signed 64-bit integers. [SF1 archive](https://datasets.ldbcouncil.org/bi-pre-audit/bi-sf1-raw.tar.zst) · [Original loader](../../../../benchmarks/LDBC-SNB-bench/src/ldbc_snb_bench/loader.clj)

| Constructor run | Elapsed seconds | Peak resident bytes |
| --- | ---: | ---: |
| Jolt `95f3aef1`, v0.8.33 | 293.81 | 267419648 |
| JVM `fc56446e` | 32.81 | 1137491968 |

These timings include startup, parsing and writing the whole typed stream. Other benchmark suites were running. For input diagnosis, a separate run of the first 256 Datoms from each table matched all 95,340 bytes, SHA-256 `e7f251925450817d076c7983e7b8588e6962eae517a75932f0c3363101217dc0`.

To repeat, set `dataset` to the SF1 directory containing `graphs/csv/raw/composite-merged-fk`. From this directory, run `jolt constructors.clj "$dataset" "$out/jolt.bin" all`. From the upstream checkout's `benchmarks/LDBC-SNB-bench` directory, run `clojure -M "$replay/constructors.clj" "$dataset" "$out/jvm.bin" all` with `replay` set to the absolute path of this directory. Compare the binaries using `cmp`. Passing `256` in place of `all` selects the per-table diagnostic.

Separately, JVM `fc56446e` reopened the full SF1 database and reproduced all 21 bundled query result digests with the result cache disabled. Its 118,797-byte canonical result file matched the archived output, SHA-256 `85429769a7834913166014a417bd0dd920dbfc750d9b3f77ac5e6cd3c0af915b`. JOLT-38 tracks full native database admission and query execution. [Full original JVM rows](sf1-recorded-jvm-rows.edn)

## Initial fixture investigation

The initial bounded replay exercised all 21 original bundled query forms in public Jolt
v0.8.33 and the pinned JVM Datalevin checkout
`fc56446e29e0384e4ce5e373c29b6c524c263255`. It extracted 684 facts from 50
entities in the existing validated official SF1 Datagen database using bounded
AVE lookups and EAV entity fetches. The seeds were seven business IDs from the
benchmark and its tests. The extraction followed selected references, examined
29 outgoing friendship records for one test witness, and skipped unrelated graph
edges. The replay created two local tiny Jolt databases and reopened both for
public `d/q`. The historical SF1 database served only as an indexed fact source.

**IS5 returned the exact original author row** `[4398046518478 "George" "Wilson"]`,
including in a separate store containing only the five query attributes, with
their unchanged schema types and values. IS1 matched the complete typed JVM row
after normalizing its birthday and creation date to epoch milliseconds. The
unmodified LDBC schema failed Jolt creation with `Unsupported attribute schema`.
The projection changes only the `:db.type/instant` columns and Date values to
longs, including Date query inputs. It preserves original query and rule forms.
Three cases reached unsupported clause checks, and sixteen reached unsupported
section checks. These are first rejection points.

## Original bundled reads

The SF1 counts below come from the original `sample-result-counts`, verified
against all raw rows in [the historical JVM oracle](sf1-recorded-jvm-rows.edn).
The original inputs, full query forms, and typed rows on the bounded slice are
in [typed-jvm.edn](typed-jvm.edn). [jolt-rows.edn](jolt-rows.edn) records every
Jolt result or exception. The check compares row counts and row values for the
two returned relations.

| Query | Operation | SF1 expected rows | Jolt on slice |
| --- | --- | ---: | --- |
| IC1 | Friends by first name | 20 | Section |
| IC2 | Friends' recent messages | 20 | Section |
| IC3 | Friends in two countries | 3 | Section |
| IC4 | New tags on friends' posts | 10 | Section |
| IC5 | New memberships | 20 | Section |
| IC6 | Tag co-occurrence | 0 | Section |
| IC7 | Recent likes | 20 | Section |
| IC8 | Recent replies | 20 | Section |
| IC9 | Friends' and friends-of-friends' recent messages | 20 | Section |
| IC10 | Friend recommendations | 10 | Section |
| IC11 | Job referrals | 10 | Section |
| IC12 | Expert search by tag class | 20 | Section |
| IC13 | Shortest path length | 1 | Clause |
| IC14 | Weighted shortest paths | 17 | Section |
| IS1 | Person profile | 1 | Epoch-normalized row match |
| IS2 | Recent messages by a person | 10 | Section |
| IS3 | Friends of a person | 29 | Section |
| IS4 | Message content | 1 | Clause |
| IS5 | Message author | 1 | Exact row match |
| IS6 | Forum of a message | 1 | Clause |
| IS7 | Replies to a message | 0 | Section |

Section blockers include `:order-by`, `:limit`, and `:with`. The clause
blockers are IC13's and IS4's `or-join`, and IS6's
`root-post` rule. The original forms also depend elsewhere on recursion,
aggregates beyond MIN, negation, query helpers, and pull. First-error counts
do not establish which combinations of these features are supported.

The JVM returned 20 results on the slice, including empty relations. Its IC10
failed with an `or` free-variable check on `?person`. The historical JVM SF1
capture returned all 10 IC10 rows. Slice-specific answers do not carry a full
SF1 count expectation. The original `core_test.clj` also exercises IC3 with
person 66, Australia/New Zealand, start 2011-01-01 and duration 365 days. Its
five expected rows are:

```clojure
[[2199023260487 "Bing" "Yang" 1 1 2]
 [4398046519949 "Arjun" "Khan" 1 1 2]
 [6597069774986 "Joe" "Fox" 1 1 2]
 [15393162798303 "Sinan" "Simsek" 1 1 2]
 [19791209306158 "Bobby" "Garcia" 1 1 2]]
```

This extra assertion is inventoried. The current replay covers the 21 bundled
inputs; the sampled full-SF1 `core_test.clj` suite was outside the bounded run.

The historical raw file was copied from
`common-lisp/bench/results/2026-12-06/ldbc-sf1/jvm-all-rows-raw.edn`.
Its SHA-256 is
`830c58687760630b7d052710d3838cbf1afb044dce3b9c216353f122f0e51331`.
This card did not rerun SF1 or produce any SF1 timings.

## Loader, updates, and auxiliary paths

- The original Spark Datagen CSV loader parses instants, projects static
  places, organizations, tag classes and tags, and loads people, relationships,
  forums, memberships, messages, tags and likes in phases through `d/datom`
  and `d/fill-db`. Public Jolt exposes neither of those loader entry points.
  The replay uses bounded public JVM index reads to extract existing facts and
  Jolt `d/transact!` to load the slice. Original CSV ingestion and its
  CSV/database audit were inventoried without replay.
- The vendored benchmark schedules independent reads. Interactive updates,
  dependent short reads, and throughput/power streams belong to the official
  driver and are outside the vendored read harness. In particular, the tiny
  `transact!` ingestion covers no official update workload. The bulk
  immutable JOB route was outside this replay.
- The pinned JVM's fixture-free parameter-source, harness and comparison tests
  were executed independently (19 tests, 74 assertions, all passing). Jolt's
  public-var probe also found
  `datoms` and `index-range`, with `entity`, `pull` and `pull-many`
  absent. The matching Neo4j suite, JVM report CLI and full audit do not
  constitute Jolt coverage.

## Replay

From the Jolt worktree, invoke `examples/jolt/parity/ldbc/replay.sh` with:

| Environment variable | Input |
| --- | --- |
| `JOLT` | Jolt v0.8.33 executable |
| `DATALEVIN_DLMDB_LIBRARY` | Built DLMDB library |
| `PINNED_JVM` | Pinned JVM checkout with compiled classes |
| `JVM_CP_FILE` | Saved classpath for the pinned checkout |
| `OFFICIAL_SF1_STORE` | Existing loaded official JVM SF1 store |
| `OUTPUT` | Directory for the new EDN captures |

For a Jolt-only replay without the full store, set `LDBC_PARITY_OUTPUT` to the
directory containing the checked-in [projected input](projected-input.edn) and
`LDBC_PARITY_SCRATCH` to a fresh temporary directory. Start the Jolt REPL
from `examples/jolt` with the library environment variable set, and evaluate
`(load-file "parity/ldbc/jolt.clj")`. This writes `jolt-rows.edn` to
`LDBC_PARITY_OUTPUT` and prints `LDBC-JOLT-OK 21 2` on success.

## Reopened typed reads

Jolt `d966baa1402c6237310b08a54701abe07d103a3a` accepted the original schema and all 684 typed facts, closed the store, then read it from a new connection. All 20 relations returned by the original JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` on this bounded fixture matched in value and order. Seven relations were nonempty. The 21st original form, IC10, raised a free-variable exception on the JVM fixture and returned an empty Jolt relation. The published SF1 instance returns ten rows for that case. The independently checked nonempty IC12 control includes both a root-class tag and a tag two hierarchy levels below it, with two replies counted distinctly. [Both engines' complete typed results](typed-native-d966baa1.edn) · [Open/reopen fixture](typed.clj) · [Nonempty and cyclic reachability controls](reachability.clj)

From this directory with its committed Jolt time provider and `DATALEVIN_DLMDB_LIBRARY`, evaluate `(load-file "typed.clj")`, then `(ldbc-typed-fixture/run! "typed-jvm.edn" "/tmp/fresh-ldbc-fixture" "/tmp/ldbc-result.edn")`. The original full-scale rows use the separate `sf1-reads.clj` capture and require the complete public transaction store.

## External SF1 parameter schedule

The original harness sampled ten inputs for each complex query with seed 42 and used the seven bundled short queries. Native and JVM independently produced the same 147-entry schedule, SHA-256 `fe56d1363065654a593f31cbda5666ee7e2f6d4a136f82e062f1128fc36d5883`. The input was the official SF1 v1 substitution archive, SHA-256 `35ed6bd8d86e9911b826421a0d514a764b2141c09e6a0df087239ae0b1d595cb`, on the complete reopened 55,076,359-fact graph. [Official substitution parameters](https://datasets.ldbcouncil.org/snb-interactive-v1-parameters/substitution_parameters-sf1.tar.zst)

All 137 non-IC14 selections matched the original JVM’s complete result count and canonical result SHA-256. Nine selections returned rows, totaling 93. The native output records every returned row, the original selection and source indices, the query time and both engine SHAs. Jolt `1a25c3f731a834809bc11ec72ec510c303eaf67f` covered the first 117 unique inputs; `2dde293b2d534f2f842856b64c8fa0a837889169` covered the 20 IC10/IC12 selections. Four IC10 inputs were also observed at the earlier source. Original JVM Datalevin was `fc56446e29e0384e4ce5e373c29b6c524c263255`. [Exact native rows and paired JVM digests](external-137.ednl.gz)

Nine external IC14 inputs raised Java heap errors in the original JVM. Its one successful external IC14 returned zero rows. The seven short entries overlap the bundled schedule; all 21 bundled queries have original JVM rows and an independent validation track. [Isolated JVM IC14 attempts](substitution-ic14-fc56446e.tar.gz)

Use `external-sf1.py --jolt JOLT --source JOLT_TREE --revision FULL_SHA --db SF1_NATIVE_DB --parameters SF1_PARAMETER_DIR --jvm-perf JVM_PERF.csv --output NEW_DIRECTORY` to check all successful selections in a JVM capture. Repeat `--query` to select named groups. Every selected row is checked by query name, parameter selection index and source index before the case counts as a match.

## Bundled weighted graph queries

On the full reopened SF1 graph, the original native benchmark at `1cf9918f2061b39e9ccd213063e391ce0d919377` matched JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` for all 10 person scores in IC10 and all 17 weighted paths in IC14, including the ordering of tied paths. The two independent native processes both checked typed rows and the upstream canonical SHA-256. Retained times were 27.88 s and 26.33 s respectively on a shared host. The additional external IC14 input with a JVM answer matched, bringing the optional schedule to 138 checked selections. The other nine exhausted the original JVM heap. [Original CLI phases, timings and rows](weighted-full-cli.tar.gz) · [Weighted rule checks and group-order controls](weighted-README.md)
