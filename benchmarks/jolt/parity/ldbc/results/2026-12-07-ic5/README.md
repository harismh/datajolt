# Reusable sparse reads on the SF1 graph

IC5 took **18.527 s** at Jolt `885f1481` and **36.561 s** at `61940806`, a **1.97× speedup**. Across all 21 original bundled queries, Jolt took **72.681 s** versus **100.214 s** on the previous Jolt revision and **3.233 s** on the saved original JVM `fc56446e`. The JVM ran the full schedule **22.48× faster** than the new Jolt revision. [Query timings, counts and digests](per-query.csv)

| Query | Jolt `61940806` | Jolt `885f1481` | JVM `fc56446e` |
|---|---:|---:|---:|
| IC1 | 12.689 s | 12.909 s | 0.185 s |
| IC3 | 25.569 s | 17.884 s | 0.432 s |
| IC5 | 36.561 s | 18.527 s | 1.069 s |
| IC7 | 9.220 s | 8.480 s | 0.057 s |
| IC9 | 0.342 s | 0.370 s | 0.147 s |
| **All 21** | **100.214 s** | **72.681 s** | **3.233 s** |

The graph join now reuses one native cursor and its argument buffers across synchronous point reads inside a read transaction. Exact attribute/value postings can return entity IDs without decoding the rest of each datom. An independent SF1 query that joins forum moderators, their messages and shared tags returned the same 12 ordered aggregates. Its warmed median fell from 101.44 to 64.77 ms. The isolated original IC5 returned all 20 ordered typed rows and fell from 54.45 to 37.71 s. [Sparse access](../../../../../../src/datalevin/jolt/sparse.jolt) · [Multiplicity, ordering and snapshot tests](../../../../../../test/jolt/sparse_bridge_reads.clj)

Each measurement opened the same revision 18 SF1 graph with 55,076,359 distinct facts on a shared 24 GiB Apple M4 Pro. Each query ran its bundled parameter once with fresh parsing and planning and the query-result cache disabled. The two full measured sums were 105.934 and 94.494 s at `61940806`, and 65.544 and 79.817 s at `885f1481`. The table gives their medians. A separate warmup summed to 91.936 s. All five processes verified exact typed results in order against the archived JVM oracle and all 105 query counts and digests matched. Whole-process peak RSS was 3.41 and 3.32 GiB in the two measured Jolt processes. Other native benchmarks shared the host. These results cover one parameter per query. [Full processes](summary.json) · [REPLs and raw captures](captures.tar.gz) · [Previous series](../2026-12-07-graph-joins/README.md)
