# Original DataScript benchmark timing entry point

Native Datalevin `601803481316f33430ee5fb7cf2cafc2705ba26c` and JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` each invoked `datalevin-bench.datalevin/-main` for all 20 named Datalevin workloads in one persistent REPL. Both used the same 20,000-person seed-42 vector from the original generator, SHA-256 `ee9e3e3a2cd560d8095991ae3b18b837b893454a6ec1019d33e289ef06fb7b11`. Their original timing macros used the default warmup, test durations, step of ten and five repeats. Each function's own time budget and resource lifecycle were preserved. Both included all eight read modes, seven recursive graphs and five write modes; the upstream shell's default selects twelve of those twenty. The earlier separate differential fully compared the actual return tuples and written triples. [Functional results](README.md) · [Full timed process and case receipts](original-timings.tar.gz)

The native process took 719.23 s with 923,484,160 bytes peak RSS. The JVM process took 283.88 s with 1,710,604,288 bytes peak RSS. They ran serially on a host shared with other parity jobs. Per-mode times below retain the precision of the original benchmark's printed median.

| Original mode | Jolt 60180348 ms | JVM fc56446e ms |
|---|---:|---:|
| q1 | 3.5 | 0.23 |
| q2 | 13 | 1.1 |
| q2-switch | 10.7 | 1.1 |
| q3 | 16.1 | 1.4 |
| q4 | 21.7 | 1.6 |
| q5 | 2811.7 | 264.5 |
| qpred1 | 74.5 | 0.76 |
| qpred2 | 62 | 0.71 |
| rules-wide-3x3 | 0.45 | 0.19 |
| rules-wide-5x3 | 7.2 | 0.6 |
| rules-wide-7x3 | 505.6 | 26.2 |
| rules-wide-4x6 | 97 | 6.9 |
| rules-long-10x3 | 0.51 | 0.08 |
| rules-long-30x3 | 1.5 | 0.21 |
| rules-long-30x5 | 3.2 | 0.31 |
| add-1 | 1590.1 | 1576 |
| add-5 | 776.6 | 449.9 |
| add-all | 612.3 | 356.6 |
| init | 3008.7 | 75.9 |
| retract-5 | 806.5 | 292.6 |


To repeat, expose the pinned engine's `src` and its own `benchmarks/datascript-bench/src` on its project classpath, provide the seeded fixture and set `DATALEVIN_DLMDB_LIBRARY` for Jolt. Load `timing.clj` in the native and original JVM REPLs and call `(datascript-timing/run-suite! people-file new-output-file engine-sha)`. The harness observes the printed latency after invoking the original entry point. Jolt evaluates the same workload without loading the JVM-specific result-cache namespace; its public query executor recomputes these results. [Replay](timing.clj) · [Seed generator](freeze_people.clj)
