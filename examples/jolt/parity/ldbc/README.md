# LDBC SNB Interactive read parity

The bounded replay exercised all 21 original bundled query forms in public Jolt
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
