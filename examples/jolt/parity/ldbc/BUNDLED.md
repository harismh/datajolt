# All 21 bundled LDBC SF1 reads

Jolt `885f1481` completed all 21 original reads in **72.681 s** across two measured processes (median). The matched Jolt `61940806` took **100.214 s** and the saved JVM `fc56446e` took **3.233 s**. IC5 fell from **36.561 to 18.527 s** with the same ordered result. [Matched graph and snapshot measurements](results/2026-12-07-ic5/README.md)

At Jolt `61940806`, the complete 21-query measurement took **79.532 s**, down from 373.266 s at `3ac7d9c7`. The original JVM `fc56446e` took 3.233 s. Both independent final Jolt processes returned every expected row in its original order. [December 7 graph-join results](results/2026-12-07-graph-joins/README.md)

Three fresh native Jolt v0.8.33 processes ran the complete original warmup query corpus in disjoint groups on the 55,076,359-fact reopened SF1 graph. Before the driver normalized any output, each query returned exactly the original typed JVM relation in its original order. Each native result count and SHA-256 also matched the official benchmark output at JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255`. The per-query times include shared-host contention. [Native original CLI reports, raw rows, and equality observations](bundled-warmup.tar.gz) · [Original typed JVM rows](sf1-exact-fc56446e.ednl)

| Query | Result rows | Jolt warmup ms | Jolt measurement ms | Jolt Datalevin SHA |
|---|---:|---:|---:|---|
| IS1 | 1 | 21.795 | 2.534 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS2 | 10 | 461.034 | 326.245 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS3 | 29 | 72.583 | 4.342 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS4 | 1 | 13.801 | 2.327 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS5 | 1 | 7.215 | 0.755 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS6 | 1 | 1.496 | 1.389 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS7 | 0 | 19.858 | 6.684 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC1 | 20 | 62185.529 | 25229.084 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC2 | 20 | 8754.656 | 2343.665 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC3 | 3 | 565162.839 | 326794.712 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC4 | 10 | 8742.431 | 6629.901 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC5 | 20 | 413012.029 | 271354.036 | `9e26bb7130f71ae2f5036e9f8e59f774550b3e32` |
| IC6 | 0 | 925.713 | 483.344 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC7 | 20 | 34118.710 | 23379.590 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC8 | 20 | 216.431 | 119.305 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC9 | 20 | 949804.690 | 849861.008 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC10 | 10 | 32623.402 | 27876.627 | `1cf9918f2061b39e9ccd213063e391ce0d919377` |
| IC11 | 10 | 4439.947 | 3585.028 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC12 | 20 | 10000.428 | 19158.284 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC13 | 1 | 6164.984 | 6496.379 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC14 | 17 | 19106.381 | 26325.700 | `1cf9918f2061b39e9ccd213063e391ce0d919377` |

All 21 original retained queries passed in the second set of three fresh processes, including identical typed results and published digests. [Retained CLI reports, timings, and raw rows](bundled-measurement.tar.gz) The complete single-revision pair is recorded below. [Public CLI reproduction](full-cli.py) · [IC10 and IC14 source and controls](weighted-README.md) · [Optional external substitution schedule](substitutions.md)

The original JVM comparator at `fc56446e29e0384e4ce5e373c29b6c524c263255` independently accepted each of the three native phase pairs, verifying matching parameter schedules, source manifests, result hashes and distinct runtime-instance IDs. The published workload covers interactive reads. Its historical Neo4j cross-system comparison documents four representation differences in IC1, IC5, IC12 and IC14. [Original comparator receipt](phase-pairs-fc56446e.edn) · [Replay](phase-pair.clj) · [Upstream comparison](../../../../benchmarks/LDBC-SNB-bench/README.md#current-local-datalevinneo4j-comparison)


## Single-revision original workload

Native Jolt `2543a93c314b6ffd4be798ee81c5cc371e34d8b2` ran all 21 bundled queries in each of two independent original CLI processes against the same reopened SF1 graph. Both passes matched every typed result in its original order and every published digest from JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. The original JVM independent-pass checker separately accepted the resulting source manifests, schedules, results and distinct process instance IDs. The warmup process took 2,108.52 s with 2,496,610,304 bytes peak RSS. The retained process took 1,071.21 s with 2,858,745,856 bytes peak RSS on the shared host. The archive contains all 42 rows of query timing and result records, the two full-precision typed outputs and the untouched original comparator receipt. [Source-pinned full processes](bundled-2543a93c.tar.gz) · [Public CLI replay](full-cli.py) · [Optional parameter schedule and JVM memory limits](substitutions.md)

## Same-host JVM query time

The saved SF1 measurement at Jolt `2543a93c` and the local original JVM `fc56446e` used the same 21 bundled parameters. All 21 ordered result hashes and row counts agree. Both reopened the graph, disabled the result cache and used the original fresh-parse-and-plan protocol. The table sums the query clocks inside each separate measurement process. Shared-host contention and a single execution per query limit precision. [Jolt measurement and query clocks](bundled-2543a93c.tar.gz) · [Local JVM measurement](sf1-measurement-fc56446e.csv)

| Selection | Queries | Jolt (s) | JVM (s) | Jolt / JVM elapsed |
|---|---:|---:|---:|---:|
| All bundled reads | 21 | 1,069.422 | 3.233 | 330.78× |
| Complex reads | 14 | 1,069.264 | 3.172 | 337.08× |
| Short reads | 7 | 0.159 | 0.061 | 2.61× |

IC9 took 529.112 s on Jolt and 0.147 s on the JVM. IC5 took 250.723 s and 1.069 s, and IC3 took 207.690 s and 0.432 s. These three queries accounted for 92.3% of the Jolt total. Jolt was faster on six of seven short reads. IS2 accounted for 149.704 ms of Jolt’s 158.820 ms short-read total. [Per-query clocks and original result digests](sf1-measurement-fc56446e.csv)
