# Full OpenRuleBench results

Jolt Datalevin `b7f66a7b901ce4c3e15ffc8b75ae9ba942060860` and original JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` passed the independent expected-result-count check in all 42 original tasks. The two engines agreed on every generated input digest, base-fact count and materialized result count in warmup and measurement. The original verifier checks cardinality. The raw reports retain its expected value for each task. [Paired raw results and process measurements](full-42.tar.gz)

On a shared Apple Silicon host, the native process took 3,775.46 seconds with 2,060,337,152 bytes peak RSS. The JVM process took 1,832.45 seconds with 1,111,490,560 bytes peak RSS using `-Xmx4g -XX:ActiveProcessorCount=4`. These process totals include generation, database loading, both evaluations and independent verification. The table shows only the original measured query duration for each task.

| Original task | Base facts | Distinct results | Jolt b7f66a7b (ms) | JVM fc56446e (ms) |
|---|---:|---:|---:|---:|
| tc:50k-cyclic-ff | 50,000 | 1,000,000 | 4,215.49 | 842.18 |
| tc:50k-cyclic-bf | 50,000 | 1,000 | 2,818.15 | 72.90 |
| tc:50k-cyclic-fb | 50,000 | 1,000 | 2,039.34 | 8.47 |
| tc:50k-acyclic-ff | 50,000 | 473,807 | 1,869.09 | 730.53 |
| tc:50k-acyclic-bf | 50,000 | 974 | 1,897.99 | 7.89 |
| tc:50k-acyclic-fb | 50,000 | 1 | 1,212.03 | 5.02 |
| tc:500k-cyclic-ff | 500,000 | 4,000,000 | 27,377.18 | 17,668.11 |
| tc:500k-cyclic-bf | 500,000 | 2,000 | 28,034.41 | 88.00 |
| tc:500k-cyclic-fb | 500,000 | 2,000 | 19,897.37 | 69.56 |
| tc:500k-acyclic-ff | 500,000 | 1,986,649 | 11,874.76 | 3,531.60 |
| tc:500k-acyclic-bf | 500,000 | 1,988 | 19,280.94 | 162.90 |
| tc:500k-acyclic-fb | 500,000 | 0 | 5,553.41 | 25.90 |
| sg:6k-cyclic-ff | 6,000 | 869,923 | 1,432.99 | 967.63 |
| sg:6k-cyclic-bf | 6,000 | 933 | 389.06 | 735.20 |
| sg:6k-cyclic-fb | 6,000 | 933 | 456.48 | 607.06 |
| sg:6k-acyclic-ff | 6,000 | 215,263 | 305.31 | 267.74 |
| sg:6k-acyclic-bf | 6,000 | 533 | 105.10 | 10.09 |
| sg:6k-acyclic-fb | 6,000 | 541 | 133.79 | 9.18 |
| sg:24k-cyclic-ff | 24,000 | 1,000,000 | 2,900.20 | 852.37 |
| sg:24k-cyclic-bf | 24,000 | 1,000 | 1,872.53 | 7,305.97 |
| sg:24k-cyclic-fb | 24,000 | 1,000 | 2,135.26 | 9,914.37 |
| sg:24k-acyclic-ff | 24,000 | 859,922 | 2,443.31 | 1,334.74 |
| sg:24k-acyclic-bf | 24,000 | 938 | 1,639.48 | 4,687.74 |
| sg:24k-acyclic-fb | 24,000 | 950 | 1,852.22 | 3,570.25 |
| join1:50k-a-ff | 250,000 | 1,000,000 | 4,004.49 | 824.15 |
| join1:50k-a-bf | 250,000 | 1,000 | 2,134.97 | 23.03 |
| join1:50k-a-fb | 250,000 | 1,000 | 2,570.39 | 22.20 |
| join1:50k-b1-ff | 250,000 | 1,000,000 | 2,384.13 | 1,355.96 |
| join1:50k-b1-bf | 250,000 | 1,000 | 1,279.31 | 19.18 |
| join1:50k-b1-fb | 250,000 | 1,000 | 1,317.46 | 18.70 |
| join1:50k-b2-ff | 250,000 | 917,680 | 1,975.63 | 875.94 |
| join1:50k-b2-bf | 250,000 | 968 | 1,205.99 | 34.07 |
| join1:50k-b2-fb | 250,000 | 934 | 1,850.14 | 47.92 |
| join1:250k-a-ff | 1,250,000 | 1,000,000 | 15,741.90 | 1,370.57 |
| join1:250k-a-bf | 1,250,000 | 1,000 | 10,347.85 | 169.02 |
| join1:250k-a-fb | 1,250,000 | 1,000 | 6,497.83 | 76.18 |
| join1:250k-b1-ff | 1,250,000 | 1,000,000 | 4,880.14 | 801.78 |
| join1:250k-b1-bf | 1,250,000 | 1,000 | 4,703.31 | 66.63 |
| join1:250k-b1-fb | 1,250,000 | 1,000 | 7,238.69 | 48.31 |
| join1:250k-b2-ff | 1,250,000 | 1,000,000 | 4,061.28 | 1,452.17 |
| join1:250k-b2-bf | 1,250,000 | 1,000 | 2,543.45 | 231.65 |
| join1:250k-b2-fb | 1,250,000 | 1,000 | 3,389.77 | 103.30 |

## Replay

Start a Jolt v0.8.33 REPL in the parity project directory of the named Jolt source checkout with `DATALEVIN_DLMDB_LIBRARY` pointing at DLMDB. Start a separate original JVM REPL with its own checkout’s `benchmarks/openrulebench/src` on its development classpath. For each engine create a fresh output directory, then evaluate these forms with absolute paths to the replay script and output directory.

```clojure
(load-file "/path/to/full-cli.clj")
(openrulebench-full-replay/run! "/output/report.edn" "/output/cases.ednl")
(shutdown-agents)
```

From this directory, run `jolt run compare-full.clj /output/jolt /output/jvm /output/comparison.edn`. A passing comparison prints `OPENRULEBENCH-FULL-EXACT 42 84`. The script reads the original task order from the source runner. [Original workload](../../../../../benchmarks/openrulebench/README.md) · [Shared replay](full-cli.clj) · [Differential](compare-full.clj)
