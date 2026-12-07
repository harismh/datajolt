# Original native OpenRuleBench driver

Jolt Datalevin `33720e6b15b3a8ecc62dd97752d54851c781752d` and original JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` ran all four default tasks in the published multi-engine `default` group. Their generated input SHA-256s, independent-oracle checks, counts and statuses agree in every row. Each runtime opened its own in-memory connections, loaded the generated Datoms, analyzed the resulting DB, ran a warmup and timed the original public query and relation materialization. The two 50K transitive-closure results contained 1,000,000 and 473,807 distinct pairs. The two 6K same-generation results contained 869,923 and 215,263 distinct pairs.

| Source | Four defaults, process wall | Peak process RSS | 21 tiny tasks, process wall | Peak process RSS |
|---|---:|---:|---:|---:|
| Jolt Datalevin `33720e6b15b3a8ecc62dd97752d54851c781752d` | 85.14 s | 771,768,320 B | 6.52 s | 211,943,424 B |
| JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` | 167.87 s | 1,381,187,584 B | 44.74 s | 571,604,992 B |

These correctness runs shared the host with other workloads. On the tiny inputs both processes also matched all 21 original TC/SG/Join1 shapes and FF/BF/FB bindings after fresh ingestion. Both runtimes subsequently completed the entire matrix, including the larger sizes and Join1. [All 42 task results](FULL.md) The four exact default measurements are in [Jolt](jolt-default.edn) and [JVM](jvm-default.edn). The 21 tiny captures are in [Jolt](jolt-differential.edn) and [JVM](jvm-differential.edn).

To check both captured matrices, run `jolt run verify.clj` from this directory. To regenerate a native default report, set `DATALEVIN_DLMDB_LIBRARY` to the local DLMDB shared library and run `jolt run -m openrulebench.datalevin --warmup 1 --iterations 1 --output report.edn tc:50k-cyclic-ff tc:50k-acyclic-ff sg:6k-cyclic-ff sg:6k-acyclic-ff` here. The committed reports list every selected task, warmup/iteration configuration, seed, generator and expected count. To repeat tiny cases, pass the report's 21 `:benchmark` strings to the same command with `--warmup 0`. The original JVM entry point takes the same arguments under the [upstream project](../../../../../benchmarks/openrulebench).
