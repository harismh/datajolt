# Math genealogy, original full JSON

Jolt `bfe2754fb41d19b672b2268b5c7106fc2e10d6ff` ran the original Math JSON-to-Datom transformation and called public `d/conn-from-datoms` for each of its four on-disk benchmark connections. Each input contained 1,837,904 Datoms. All four rule relations matched every name returned by JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255`. An independent process reopened one of the four native stores, extracted the three direct forms from the actual upstream test and compared every returned name. Q1–Q4 had 2, 34,073, 29,317 and 135 names. [All seven digests and process measurements](verified.json)

Place the decompressed `benchmarks/math-bench/data.json.gz` under `data.json` beside this directory's `deps.edn` in a scratch copy. From that directory run Jolt v0.8.33 with `DATALEVIN_DLMDB_LIBRARY` set to the native DLMDB library. The JVM oracle directory holds one EDN vector of names per case, named `fc56446e-q1-rules.edn` through `fc56446e-q4-rules.edn` and `fc56446e-q1-direct.edn` through `fc56446e-q3-direct.edn`. Digests in the receipt permit verification of regenerated oracle files.

~~~clojure
(load-file "verify.clj")
(math-original-parity/verify! "/path/to/jvm-oracle" "/path/to/rules.ednl")
~~~

Start a fresh native REPL for the direct read using the original Q1 storage path. `direct.clj` loads the quoted forms, including their list-form patterns, directly from the upstream test file.

~~~clojure
(load-file "direct.clj")
(math-original-direct/verify! "/path/to/benchmarks/math-bench/test/datalevin_bench/core_test.clj"
                              "/path/to/math-q1-store" "/path/to/jvm-oracle" "/path/to/direct.ednl")
~~~

The rule process took 494.96 seconds, including parsing 93.6 MB of JSON, four full admissions and all rule comparisons, with 4,208,508,928 bytes peak RSS. The reopened direct process took 103.88 seconds and peaked at 2,601,713,664 bytes. Other correctness workloads ran concurrently throughout both measurements.
