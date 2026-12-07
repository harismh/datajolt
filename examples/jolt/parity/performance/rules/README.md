# OpenRuleBench 500K cyclic bound transitive closure

The published native `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860`
measured BF at 28,034.412 ms and original JVM
`fc56446e29e0384e4ce5e373c29b6c524c263255` at 88.004 ms.
The persistent REPL controls used the same original graph generator,
500,000 distinct edges on 2,000 nodes, graph RNG seed 42, and bound
entity 1. Both engines verified input digest
`3051cf128f4547bf0fab68c3be68a6bfdd9a31628cd8f7e1040498835213bd42`
and returned all 2,000 endpoints, including the seed because a cycle
reaches it. The input and independent indexed traversal agreed with each
query result set.

## Query timer and stage costs

| Same loaded graph, milliseconds | Native | JVM |
| --- | ---: | ---: |
| BF first query | 14,454.555 | 211.593 |
| BF repeated | 13,331.205 | 69.252 |
| FB reversed endpoint control | 21,888.927 | 65.518 |
| BF exhaustive public EAV traversal | 13,147.301 | 531.270 |
| FB exhaustive public AVE traversal | 2,829.675 | 509.775 |

Generation, database loading and analysis were outside the query timer.
There was one explicit GC before the timed controls. The JVM result
cache was disabled. The same loaded database was retained across these
comparisons. The published suite creates and loads separate databases
per pass. The host was shared.

The instrumented native BF operation took 18,534.842 ms. One unbound
`:edge` probe materialized the entire 500,000-pair base relation in
4,280.384 ms. The closure stage used 14,246.238 ms. That stage includes
preparing the node map and 13,875.555 ms in the bound goal evaluator,
which builds adjacency in both directions and invokes the traversal.
The forward `reachable` call alone took 11,629.537 ms. Both independent
indexed traversals checked 2,000 adjacency buckets and 500,000 arcs.
The bound seed yields a small result compared with FF's four million
pairs, while its reachable component still covers the entire graph.
[Native operator receipt](native-bound.ednl) · [JVM timing and explain](jvm-bound.ednl)

## Isolating frontier cost

On the same already-built forward adjacency, the original lazy-frontier
traversal and a replay-only queue were run in ABBA order. The original
took 9,061.690 and 8,660.206 ms. The queue took 148.873 and 142.380 ms,
visited all 500,000 edges, queued 2,000 nodes and returned the exact
same endpoint set. The original forms a lazy concatenation as it
expands each new node and skips duplicate vertices when dequeuing.
The control deduplicates before enqueueing. This comparison excludes
building the base relation and adjacency. The production engine still
uses the original frontier at the tested revision.
[Frontier control receipt](native-frontier.ednl)

The JVM query explanation shows the recursive call in the late clauses
under the conventional outer plan. JFR call stacks show the specialized
bound EAV rule evaluator beneath that plan, including indexed tuple
probes and the post-switch adjacency loop. In five interleaved repeats,
the default forward median was 89.683 ms, and 91.207 ms without output
saturation. Keeping indexed probes and retaining saturation took
7.746 ms, while forcing index-only traversal without saturation took
232.653 ms. The default can switch to a primitive full-attribute
adjacency scan. The JVM can stop forward expansion when it has already
found every distinct possible target. The sampled stacks aggregate
all switch configurations, so they do not give exact default-path
edge counts. [JVM switch controls](jvm-path.ednl)

The five-second native OS sample found the GC routine in 90 of 873 main
thread samples. Unsymbolized JIT frames prevent attributing those
samples to one operator. Whole-process RSS and CPU include generation,
loading, repeated traversal and diagnostics. These are not per-query
allocation measurements. [Process and sampled CPU evidence](profile-metadata.edn)

## Replay

Use the frozen runtime revision named above and its original benchmark
classpath. In each real REPL load `bound-closure.clj` and invoke
`(openrulebench-bound-profile/run! :jolt "/out/native.ednl")` or the
same form with `:jvm`. Use a fresh output path. For the JVM switch sweep,
load `jvm-rule-path.clj` and invoke
`(openrulebench-jvm-path/compare-paths! "/out/jvm-path.ednl" "/out/paths.jfr")`.
For the native frontier control, load `frontier-control.clj` and invoke
`(openrulebench-frontier-control/run-control! "/out/native-frontier.ednl")`.
