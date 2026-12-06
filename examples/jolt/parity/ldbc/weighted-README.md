# Native SF1 weighted interaction and recommendation

The native replay opens revision 18 of the complete SF1 DLMDB graph.
It contains 55,076,359 facts. The bundled replay checks the input forms
and rule program against the registry before running the unchanged
public `d/q`. It compares ordered rows with the original JVM capture
at `fc56446e29e0384e4ce5e373c29b6c524c263255`. The external probe
independently asserts both reopened version and fact count.

A bound-rule plan recognizes two bound endpoints linked by a fact and
one or more existential classifications. It shares endpoint postings
across directional and classification alternatives, follows the
smaller side where the relation supports a reverse lookup, and
deduplicates identical rule tuples. A single edge may still contribute
two distinct weights. A separate plan recognizes a base row, one
contribution per qualifying entity, and one extra contribution when a
numeric membership witness exists. Its matcher requires the original
minimum-witness negation shape. Independent point filters may run first.
Patterns expecting one of the contribution outputs still wait for that
output. Unrecognized and unsupported shapes use the existing rule and
branch evaluator.

Before the change, the pinned IC14 path-only probe returned 17 paths in
10,818 ms. The first bound interaction pair returned 12 tuples in
3,767 ms. The first structural edge plan reduced that pair to 2,339 ms
before adding reverse traversal. IC10 produced 192 eligible people in
2,433 ms when run without scoring. The prior eager scorer could start
as soon as a person was bound, before the birthday filter. A full
scoring run with that scheduling still in place had produced no rows
when stopped after more than four minutes.

The native witnesses exercise duplicate derivations, distinct weights,
reverse edge direction, unindexed relations, overlapping membership
values, an empty domain, a zero contribution row, and both independent
and output-dependent filters. The original IC10 mini-graph also
exercises zero, one and multiple friend paths, exclusion of a direct
friend, and a reply that does not count as a post.

## Reproduce

Set `DATALEVIN_DLMDB_LIBRARY` to the native library. Use Jolt v0.8.33 and
the combined native source `2dde293b2d534f2f842856b64c8fa0a837889169`.

```sh
python3 examples/jolt/parity/ldbc/weighted-replay.py \
  --jolt /absolute/jolt --store /absolute/closed-sf1-db --out /absolute/capture \
  ic10 ic14 external
```

From `examples/jolt/parity/ldbc`, run `jolt -M weighted-witness.clj
FRESH_DB` and `jolt -M weighted-witness.clj FRESH_DB unindexed` for
the equivalent generic interpretations. Run `jolt -M
weighted-friend-fixture.clj FRESH_DB` for the original IC10 mini-graph,
and `jolt -M weighted-profile.clj SF1_DB` for the three timing stages.
