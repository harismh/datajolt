# YCSB parity

The Jolt and JVM drivers use the original workload generator and Datalevin KV and Datalog handlers. Each case loads its own database for warmup and a separate database for measurement. After each phase, both drivers read every application key through the public store and hash all ten fields. The original driver also checks the final record count, the shape of every field, and the complete ordered pages in workload E.

The published configuration uses seed 17, 10,000 initial records, 20,000 warmup operations, 100,000 measured operations, one and eight workers, batch size one, and strict durability. The second capture uses seed 42. Each seed and connection mode has 24 cases from six workloads, two worker counts and two APIs. [Upstream YCSB benchmark](../../../../benchmarks/ycsb-bench/README.md)

JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` completed all 24 cases for each of three configurations. Each of the 144 phases passed the original validation and strict WAL checks. At seed 17, independently running the server on loopback reproduced the embedded field digests and operation counts in all 28 deterministic phases. The archive contains all 72 original receipts, their hashes and the process timing reports. [JVM captures](jvm-fc56446e.tar.gz)

| JVM configuration | Cases | Whole-run seconds | Peak resident bytes reported by `time -l` |
| --- | ---: | ---: | ---: |
| Embedded, seed 17 | 24 | 216.38 | 1,273,839,616 |
| Embedded, seed 42 | 24 | 130.05 | 1,406,189,568 |
| Separate server process, seed 17 | 24 | 756.34 | 3,282,452,480 |

Other suites ran concurrently. The remote peak covers the driver invocation.

## Generate and compare

Use a Jolt v0.8.33 project with the Jolt checkout's `src` and `benchmarks/ycsb-bench/src` on its classpath and set `DATALEVIN_DLMDB_LIBRARY`. For the JVM use the pinned upstream checkout and its benchmark classpath, including `benchmarks/host-control/src` and compiled Datalevin classes. Set `parity` to the absolute path of this directory. Use full 40-character engine commit SHAs and fresh output directories.

```sh
jolt "$parity/embedded/native.jolt" "$out/jolt" "$jolt_sha" 17 10000 100000 20000 1,8
clojure -M:jvm "$parity/reference.clj" "$out/jvm" "$jvm_sha" embedded 17 10000 100000 20000 1,8
bb "$parity/compare.clj" "$out/jolt" "$out/jvm" "$jolt_sha" "$jvm_sha" embedded 17 "$out/compared.edn"
```

The JVM driver also accepts `remote` to start the original separate Datalevin server on loopback. It records the server's connection topology and uses independent remote Datalog handles by default.

For each phase the verifier checks the exact configuration, the original runner's validation, the completed operation totals, the expected record count including inserts, and acknowledged strict WAL durability. It compares complete field hashes for every single-worker workload and for read-only workload C at eight workers. Eight-worker write workloads can legally interleave updates to the same key. The report retains both observed field hashes and both operation counts for these cases. For workloads without inserts it also checks the deterministic operation mix.

The hash input iterates application keys in generator ordinal order. Each key is followed by the number of fields and the field values in storage order. Strings are UTF-8 with a four-byte big-endian byte length prefix. The field count is a four-byte big-endian integer.

The published YCSB generator produces ASCII keys. In a separate indexed Unicode range check, JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` returned zero rows between U+1F600 and U+E000 inclusive, with both keys present. Its unbounded result sort put U+1F600 first. Jolt's scalar predicates include both keys in that interval. The shared ordered-page fixture covers Unicode result sorting, tied keys, missing fields, and prepared reads after a write and reopen.
