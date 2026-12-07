# Where the Stock-Level transaction spends time

Jolt Datalevin `bec3aca6c86ddb5c53fab4d20a455b1886408c8f` and JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` ran the original `datalevin-tpcc.txns/stock-level!` against separate loopback servers and independent clones of the frozen two-warehouse seed. We kept warehouse 1 and district 1 fixed and varied threshold 15, 16 and 17. Both engines returned exactly 14, 18 and 19 low-stock items across all 18 paired calls. The six middle calls ran without timing hooks. On the other twelve we recorded five consecutive public calls inside the handler. Each range returned the same 20 most recent order IDs. There were no writers or competing terminals in these control processes. Other unrelated jobs shared the machine.

| Measured scope | Jolt | JVM |
|---|---:|---:|
| Warm handler, six uninstrumented calls, median | 91.180 ms | 13.288 ms |
| Last six instrumented handlers, sum | 470.568 ms | 138.605 ms |
| Final aggregate query in those six, sum | 354.823 ms | 18.978 ms |
| Final aggregate in those six, median | 53.193 ms | 2.627 ms |
| Client peak RSS including startup | 279,478,272 B | 702,054,400 B |
| Server peak RSS including startup | 1,578,532,864 B | 1,039,466,496 B |

The native final aggregate accounted for 75.4% of client-observed time across the final six calls. In addition to server computation, each time includes request encoding, transport and client decoding. A single-terminal warm diagnostic on an unchanged database and a full original four-terminal schedule with competing writers have different boundaries. On the genuine full schedule 397 Stock-Level calls averaged 2,304.50 ms and 14.48 ms, respectively. The no-writer diagnostic does not determine the cause of that entire difference. [Full original W2/T4 run](../../tpcc/README.md) · [Native stage samples](jolt-rows.edn) · [JVM stage samples](jvm-rows.edn)

## Work behind the final query

We took the exact final query and its input tuple from the original public handler and reopened the two closed test databases locally to inspect its execution. The 20 order IDs matched on both, and both returned 14 at threshold 15. Jolt performed 1,214 pattern probes yielding 1,393 triples, including 199 inverse item lookups that produced 398 warehouse/item candidates, followed by 398 per-entity warehouse probes and 199 quantity probes. JVM explain reported batched bound-AVE and grouped bound-EAV stages with cardinalities 20→199→199→199→398, then a 398-row quantity stage. The JVM engine rewrote the distinct aggregate after establishing uniqueness. This explains a concrete difference in how the repeated lookups run. The two physical counters measure different operations. The local JVM explain attributed 0.821 ms to execution and 12.621 ms to preparation on this diagnostic call. [Complete native probe counts](jolt-operators.edn) · [Complete original JVM physical plan](jvm-operators.edn)

A separate native full-seed control captured one revision, changed item 60,524's home quantity from 39 to 1 in a later transaction, and alternated five-call samples on the old and current views in ABBA order. The old view always returned 14, the current one 15. The two old-view arm medians were 76.828 and 78.811 ms. The current-view medians were 44.728 and 41.219 ms. A separately instrumented old/current pair performed zero complete historical EAV walks. Historical indexed reads are measurably costlier in this case. Queueing and simultaneous transactions can still contribute to the original four-terminal means. A discriminating next test would instrument the same server-side query stages and lock-wait durations under the actual four-terminal schedule. [Old and current observations](stock-views.edn)

## Replay

Start each pinned engine's normal server with an independent copy of its closed W2 seed, using its original TPC-C namespaces and the same workload configuration as the original 10K run. In a client REPL load `stock-stages.clj`, then evaluate `(stock-stage-probe/profile! uri output)`. After both servers stop, run `jolt run check.clj jolt-rows.edn jvm-rows.edn` to compare all 18 results and compute the stage metrics. In each engine's embedded REPL load `stock-operators.cljc` and call `(stock-operators/run! private-db-path output)` on its closed test store. On a **fresh private copy** of the original native W2 seed use `jolt run stock-views.jolt copy-path output` for the one-stock-update control. [Public query probes](stock-stages.clj) · [Physical counters and explain](stock-operators.cljc) · [Retained-revision control](stock-views.jolt)

## One-warehouse New-Order

Jolt Datalevin `d5c3a1ff01ee4ff69dc9d349db3d2497d5b1565e` and JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` also ran the original New-Order handler on two dedicated server clones of the closed W1 seed. The original seed-42 input generator produced six orders with 10, 15, 11, 8, 9 and 14 lines. The nine-line order ended in an expected invalid-item rollback. We pinned the wall-clock timestamp so every order's complete report, including amounts, line items and rollback fields, could be compared exactly. All six matched. The two processes ran sequentially on the shared host.

| Four instrumented original orders | Public calls | Jolt ms, sum | JVM ms, sum |
|---|---:|---:|---:|
| `d/db` | 47 | 131.75 | 0.67 |
| `d/pull` | 97 | 530.40 | 435.56 |
| `d/transact!` | 46 | 475.01 | 315.07 |
| Whole handler | 4 | 1,149.30 | 799.74 |

The port sent 199 application requests, including 47 to retrieve a database view. The JVM sent 156 requests, including just four database metadata reads. Both issued exactly 97 network pulls and 46 writes. The reference handles most `d/db` calls locally on the transaction-bound connection. Other costs, including pulls and writes, are substantial on both. The 10K full W1/T1 mean was 342.04 vs 11.12 ms over 4,433 New-Order attempts. This six-order cold-process control does not reproduce a steady-state mean over 4,433 orders. [Original full per-class measurements](../transactions/README.md)

We tested the extra requests directly without changing production. Within each New-Order transaction, a diagnostic wrapper returned the most recent successful `d/transact!` report's `:db-after` on a subsequent read of the same scope. The first read still went to the server. The original and report-reuse variants ran on four fresh native server/store pairs in ABBA order. The four traced orders used 199, 156, 156 and 199 application requests, respectively. Total traced time was 1,247, 591, 1,017 and 1,268 ms. Across 24 native orders, every input and entire result matched the original JVM, including rollback. This supports reusing acknowledged views within a single transaction when no other write to that scope intervenes. A production change would also need to preserve intermediate-view and abort behavior for callers beyond this benchmark. [Exact rows for all six replays](new-order-rows.tar.gz)

To replay, start each pinned server on a private clone of its closed W1 seed, load `new-order-stages.cljc` in a matching client REPL and call `(new-order-stages/profile! uri output)`. For the within-transaction control, pass `true` as a third argument. Start each arm with a fresh clone. The comparison uses application request counts from Jolt's exchange call and the JVM's real outbound protocol writer. Instrumentation excludes connection open and close. [Original-case checker](new-order-check.clj) · [ABBA checker](new-order-view-check.clj) · [Public-call probe](new-order-stages.cljc)
