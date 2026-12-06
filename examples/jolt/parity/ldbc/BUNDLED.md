# All 21 bundled LDBC SF1 reads

Three fresh native Jolt v0.8.33 processes ran the complete original warmup query corpus in disjoint groups on the 55,076,359-fact reopened SF1 graph. Before the driver normalized any output, each query returned exactly the original typed JVM relation in its original order. Each native result count and SHA-256 also matched the official benchmark output at JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255`. The per-query times include shared-host contention. [Native original CLI reports, raw rows, and equality observations](bundled-warmup.tar.gz) · [Original typed JVM rows](sf1-exact-fc56446e.ednl)

| Query | Result rows | Jolt warmup ms | Jolt Datalevin SHA |
|---|---:|---:|---|
| IS1 | 1 | 21.795 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS2 | 10 | 461.034 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS3 | 29 | 72.583 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS4 | 1 | 13.801 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS5 | 1 | 7.215 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS6 | 1 | 1.496 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IS7 | 0 | 19.858 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC1 | 20 | 62185.529 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC2 | 20 | 8754.656 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC3 | 3 | 565162.839 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC4 | 10 | 8742.431 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC5 | 20 | 413012.029 | `9e26bb7130f71ae2f5036e9f8e59f774550b3e32` |
| IC6 | 0 | 925.713 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC7 | 20 | 34118.710 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC8 | 20 | 216.431 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC9 | 20 | 949804.690 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC10 | 10 | 32623.402 | `1cf9918f2061b39e9ccd213063e391ce0d919377` |
| IC11 | 10 | 4439.947 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC12 | 20 | 10000.428 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC13 | 1 | 6164.984 | `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` |
| IC14 | 17 | 19106.381 | `1cf9918f2061b39e9ccd213063e391ce0d919377` |

The forum and weighted subsets have also passed separate retained measurement runs. A single-revision pair of complete 21-query processes is tracked on JOLT-38. [Public CLI reproduction](full-cli.py) · [IC10 and IC14 source and controls](weighted-README.md) · [Optional external substitution schedule](substitutions.md)
