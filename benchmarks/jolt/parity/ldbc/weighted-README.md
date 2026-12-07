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
minimum-witness negation shape. Independent anchored EAV and AVE filters can run first. Patterns expecting
a contribution output still wait for it. For the bundled three-hop query,
this verifies the last edge before running the weighted alternatives. Unrecognized and unsupported shapes use the existing rule and
branch evaluator.

Before the change, the pinned IC14 path-only probe returned 17 paths in
10,818 ms. The first bound interaction pair returned 12 tuples in
3,767 ms. The first structural edge plan reduced that pair to 2,339 ms
before adding reverse traversal. IC10 produced 192 eligible people in
2,433 ms when run without scoring. The prior eager scorer could start
as soon as a person was bound, before the birthday filter. A full
scoring run with that scheduling still in place had produced no rows
when stopped after more than four minutes.

The original IC14 orders by weight only. Two pairs tie at weights 5.5
and 2.5. The pinned JVM visits ordinary aggregate groups in its
`QueryKey.KeyMap` order before the stable sort. Jolt now preserves that
behavior for unwindowed ordered count-distinct queries with two or
more long grouping columns and up to 8,192 groups. The helper
reproduces the original FNV/Murmur group hash, Eclipse bucket spread,
collision chains, and resize order. It preserves the original declared
sort keys and uses the existing generic path outside this compatibility
range. Within a collision chain the encounter order can still depend on
the physical join. A separate pinned JVM process supplied 30 matching
aggregate-order witnesses, including deliberate collisions, repeated
insertion permutations, and resize thresholds.

The native witnesses exercise duplicate derivations, distinct weights,
reverse edge direction, unindexed relations, overlapping membership
values, an empty domain, a zero contribution row, and both independent
and output-dependent filters. The original IC10 mini-graph also
exercises zero, one and multiple friend paths, exclusion of a direct
friend, and a reply that does not count as a post.

## Frozen native results

Each row below is a fresh process on the reopened full SF1 store.
The bundled rows matched the exact JVM vectors in their original order.

| Control | Matched rows | Query milliseconds | Whole process seconds | Maximum RSS bytes |
| --- | ---: | ---: | ---: | ---: |
| [Bundled IC14](weighted-ic14.ednl) | 17 | 21,986.569 | 25.30 | 399,278,080 |
| [Bundled IC10](weighted-ic10.ednl) | 10 | 31,256.419 | 34.60 | 811,614,208 |
| [External IC14](weighted-external.ednl) | 0 | 5.705 | 4.77 | 203,177,984 |

These timings measure verification under a shared host load.

## Reproduce

Set `DATALEVIN_DLMDB_LIBRARY` to the native library. Use Jolt v0.8.33 and
the combined native source `1cf9918f2061b39e9ccd213063e391ce0d919377`.

```sh
python3 benchmarks/jolt/parity/ldbc/weighted-replay.py \
  --jolt /absolute/jolt --store /absolute/closed-sf1-db --out /absolute/capture \
  ic10 ic14 external
```

From `benchmarks/jolt/parity/ldbc`, run `jolt -M weighted-witness.clj
FRESH_DB` and `jolt -M weighted-witness.clj FRESH_DB unindexed` for
the equivalent generic interpretations. Run `jolt -M
weighted-friend-fixture.clj FRESH_DB` for the original IC10 mini-graph,
and `jolt -M weighted-profile.clj SF1_DB` for the three timing stages.

To regenerate the group-order cases, run `weighted-jvm-group-fixture.clj`
with pinned JVM `clojure.main` and the original compiled classes. The
archived output is available for the native comparison.

```sh
gzip -dc weighted-jvm-group-fc56446e.edn.gz > /absolute/jvm-groups.edn
jolt -M weighted-group-witness.clj /absolute/jvm-groups.edn
```

The external comparison uses official schedule selection index 5,
original source index 50. The pinned JVM returned zero rows. The other
nine original IC14 external selections failed with Java heap exhaustion,
so only this input has a JVM result available for direct comparison.
See [the original external JVM capture](substitution-ic14-fc56446e.tar.gz).
