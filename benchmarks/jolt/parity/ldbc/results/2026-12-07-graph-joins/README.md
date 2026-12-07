# Ordered graph joins and finite reference domains on SF1

Jolt `61940806` answered all 21 original bundled queries in **79.532 s**, down from **373.266 s** at `3ac7d9c7` on the same reopened graph. That is **4.69×** faster between Jolt revisions. The saved original JVM `fc56446e` took **3.233 s**. Jolt took **24.60×** as long as the JVM. [Per-query times and answer digests](per-query.csv) · [Whole-process times and peak RSS](summary.json)

| Query | Jolt `3ac7d9c7` | Jolt `62136fce` | Jolt `61940806` | JVM `fc56446e` |
|---|---:|---:|---:|---:|
| IC2 | 2.876 s | 0.223 s | 0.212 s | 0.149 s |
| IC3 | 88.833 s | 85.942 s | 14.058 s | 0.432 s |
| IC5 | 38.792 s | 38.415 s | 30.316 s | 1.069 s |
| IC9 | 204.434 s | 0.275 s | 0.289 s | 0.147 s |
| **All 21** | **373.266 s** | **159.668 s** | **79.532 s** | **3.233 s** |

The largest remaining query is IC5 at 30.32 s (38% of Jolt time), followed by IC3 at 14.06 s. Jolt won 6 of 21 individual timings. Each retained measurement ran each bundled parameter once on a shared M4 Pro. [Full breakdown](per-query.csv)

## What changed

An ordered read can now build a bounded domain from independently anchored graph clauses and traverse the indexed ranking attribute. It stops once later index values cannot change the top results, finishing boundary ties. The planner abandons this path if it exceeds its work budget or cannot preserve the ordering. An independent ascending country → city → person query returned the same seven typed rows and fell from 2,153.854 ms to 13.863 ms. The fixture checks missing properties, repeated paths, ties, plain ordered index eligibility and snapshots across a peer write. [Graph planner](../../../../../../src/datalevin/jolt/query/ordered_join.cljc) · [Regression fixture](../../../../../../test/jolt/ordered_graph.clj)

For a disjunction that restricts an indexed reference to a small set of known values, the executor can use those values before expanding the rest of the join. The typed key and original branch checks preserve the query’s semantics. On an independent company and country aggregation, Jolt returned the same two group counts (31 and 48). Full entity reads fell from 1,575 at `e7383d47` to 79 at `6d778444` and the measured query took 80.299 → 13.072 ms. [Planner and join implementation](../../../../../../src/datalevin/jolt/query.cljc) · [Independent graph probes](captures.tar.gz)

## Measurement

Each Jolt process reopened the same SF1 revision 18 with 55,076,359 distinct facts. Jolt and the saved JVM run used the original 21-query parameter schedule, fresh parsing and planning, and a disabled query-result cache. Each Jolt process verified all ordered typed results against the saved original JVM oracle. Independent checks compared each row count and SHA-256 to the original JVM timing file. The final warmup and measurement ran in different processes and summed to 102.156 s and 79.532 s respectively. The final measured process took 80.53 s wall time and reached 3.53 GiB peak RSS. The prior Jolt process reached 3.61 GiB. These timings cover the bundled parameters. The earlier public run at `2543a93c` took 1,069.422 s on the same schedule. [REPL captures and replay](captures.tar.gz) · [Earlier original runs](../../BUNDLED.md)
