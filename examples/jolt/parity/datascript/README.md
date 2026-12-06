# DataScript benchmark workload parity

**All 20 original Datalevin modes match at full input scale.** Jolt `77f7535bb018719544f26d7a85de6980b8d68972` and original JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` produced identical sorted EDN values for eight positive queries, seven recursive graph queries and five write modes. Each engine used the same 20,000 people from the original generator, with seed 42. The five write checks compared every resulting entity/attribute/value triple. [Per-mode cardinalities and SHA-256s](verified.json) · [Original benchmark](../../../../benchmarks/datascript-bench)

| Upstream workload | Jolt 77f7535bb018 and JVM fc56446e29e0 |
|---|---|
| Eight named reads | 2,499; 2,499; 2,499; 1,208; 1,208; 20,000; 9,997; 9,997 matching tuples, in q1, q2, q2-switch, q3, q4, q5, qpred1, qpred2 order |
| Four wide graph cases | 93; 1,089; 9,886; 9,109 matching reachable pairs |
| Three deep graph cases | 165; 1,395; 2,325 matching reachable pairs |
| init, add-all and add-5 | 100,000 triples on 20,000 entities each |
| add-1 | 100,000 triples on 100,000 entities; a string tempid is local to each of the 100,000 separate transactions |
| retract-5 | Zero remaining triples after the same 20,000 retractions |

The extractor reads the original JVM-compatible function definitions from the pinned checkout and invokes their actual transactions, queries, schemas and graph generators. Each mode ran in a separate REPL. It substitutes one correctness invocation for the benchmark's timing macro, freezes the generator input and observes the final state before close. For retractions it replays the original JVM shuffle and verifies that its input covers the complete current entity set. The recursive wide graph builder deliberately retains the upstream's `:db/add` map key and its interleaved allocation of anonymous and explicit entities. The comparison covers Datalevin's implementations of these benchmark operations. DataScript and Datomic are separate upstream performance comparators. A separate run invoked the original Datalevin timing entry point for all 20 named modes with its unmodified timing macros. [Published timing modes and results](TIMINGS.md) [Extractor](extract.clj) · [State capture](capture.clj) · [Frozen retract order](retract-order.edn)

## Replay

Prepare original JVM Datalevin at the SHA above, compile its Java classes, and save `clojure -Spath -M:dev` to a classpath file. Set `DATALEVIN_DLMDB_LIBRARY` and `JOLT` for Jolt v0.8.33. From the Jolt worktree:

```sh
upstream=/path/to/original-jvm
jvm_cp=/path/to/jvm.cp
probe=examples/jolt/parity/datascript
clojure -M "$probe/freeze_people.clj" "$upstream" /tmp/people20k.edn
python3 "$probe/replay.py" --upstream "$upstream" --jvm-cp "$jvm_cp" \
  --people /tmp/people20k.edn --retract-order "$probe/retract-order.edn" \
  --engine jvm --output /tmp/datascript-jvm
python3 "$probe/replay.py" --upstream "$upstream" --jvm-cp "$jvm_cp" \
  --people /tmp/people20k.edn --retract-order "$probe/retract-order.edn" \
  --engine jolt --oracle /tmp/datascript-jvm --output /tmp/datascript-jolt
```
