# All 21 bundled LDBC SF1 reads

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

All 21 original retained queries passed in the second set of three fresh processes, including identical typed results and published digests. [Retained CLI reports, timings, and raw rows](bundled-measurement.tar.gz) A single-revision pair of complete 21-query processes is tracked on JOLT-38. [Public CLI reproduction](full-cli.py) · [IC10 and IC14 source and controls](weighted-README.md) · [Optional external substitution schedule](substitutions.md)

The original JVM comparator at `fc56446e29e0384e4ce5e373c29b6c524c263255` independently accepted each of the three native phase pairs, verifying matching parameter schedules, source manifests, result hashes and distinct runtime-instance IDs. The published workload covers interactive reads. Its historical Neo4j cross-system comparison documents four representation differences in IC1, IC5, IC12 and IC14. [Original comparator receipt](phase-pairs-fc56446e.edn) · [Replay](phase-pair.clj) · [Upstream comparison](../../../../benchmarks/LDBC-SNB-bench/README.md#current-local-datalevinneo4j-comparison)
