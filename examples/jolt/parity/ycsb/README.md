# YCSB parity

All 24 published remote configurations at seed 17 and all 24 embedded configurations at seeds 17 and 42 have passed against JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. Each matrix has 14 deterministic cases that match the exact final fields in both phases, plus ten concurrent-write cases that passed the original checks for legal operation interleavings. The remote matrix lists the Jolt commit used for each case. [24 remote cases, times and source SHAs](remote-24.json) · [Final single-worker Datalog E replay](range-Datalog-E.md)

The Jolt and JVM drivers use the original workload generator and Datalevin KV and Datalog handlers. Each case loads its own database for warmup and a separate database for measurement. After each phase, both drivers read every application key through the public store and hash all ten fields. The original driver also checks the final record count, the shape of every field, and the complete ordered pages in workload E.

The published configuration uses seed 17, 10,000 initial records, 20,000 warmup operations, 100,000 measured operations, one and eight workers, batch size one, and strict durability. The second capture uses seed 42. Each seed and connection mode has 24 cases from six workloads, two worker counts and two APIs. [Upstream YCSB benchmark](../../../../benchmarks/ycsb-bench/README.md)

For single-worker remote KV at seed 17, Jolt `336d40d18ac4eee09e81651c29fad28fb0bfd2c2` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` matched all operation counts and final field digests for A, B, C, D and F, in both phases. Each driver connected to a separate server. Jolt reached the original 600-second measured-phase timeout on E. The JVM completed E in 30.31 seconds. Jolt `693aff025fb1a601b4f5874ac6e2780041b7a0db` subsequently matched both exact final hashes for E. [Single-worker range replay](range-KV-E.md) [Eight-worker range replay](range-KV-E8.md) [Six workload outcomes, timings and sampled native process memory](remote-kv-1t-336d40d1-fc56446e.json)

Single-worker remote Datalog on Jolt `336d40d18ac4eee09e81651c29fad28fb0bfd2c2` matched JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` for A, B, C, D and F. Each phase matched every field and the exact operation counts. Datalog E passed warmup and reached the original 600-second measured-phase timeout at that Jolt revision. [Six Datalog outcomes and per-process native memory](remote-datalog-1t-336d40d1-fc56446e.json)

At eight workers, Jolt `109f5945a0cca1ed9e09d940d3bdceaa67969cba` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` passed all ten separate-server A/B/C/D/F configurations across KV and Datalog. A new process on each side reopened both phase stores and hashed every field. Both C cases matched exactly. All eight concurrent-write cases passed the interleaving checks. The ten measured phases sum to 943.07 seconds on Jolt and 48.08 seconds on the JVM for one million operations per engine. The largest sampled client/server RSS values were 289,308,672/340,819,968 bytes on Jolt and 1,166,458,880/3,176,300,544 bytes on the JVM. Processes shared the host with other benchmark suites. [Ten paired reports, reopen digests, timings and memory](remote-8-workers-abcdf-109f5945-fc56446e.tar.gz)

Eight-worker remote Datalog E also passed at Jolt `109f5945a0cca1ed9e09d940d3bdceaa67969cba` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. Jolt completed the 20,000 warmup and 100,000 measured operations in 55.74 and 247.84 seconds. The independent JVM run took 2.56 and 11.30 seconds. The two engines completed 5,027 and 4,989 measured inserts respectively. The fresh readers verified the resulting 15,027 and 14,989 records, and the original driver validated the ordered pages in each concurrent schedule. Together with KV E this completes all 12 published eight-worker remote cells. [Two full runs, closed-store digests and process memory](remote-datalog-e-8t-109f5945-fc56446e.tar.gz)

Jolt `568871c6596677f3bd7dacb526b19bdfdd7c0d63` passed all 24 published embedded cases at seed 17 against JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. Fourteen cases matched every final field after both warmup and measurement. The other ten passed the concurrent write checks described below. Across 2.4 million measured operations, the sum of the 24 measured phase durations was 841.37 seconds on Jolt and 69.11 seconds on the JVM. Each native case ran in a fresh process. Both engines used separate freshly loaded stores for warmup and measurement. [24 native receipts, per-case process metrics, and comparison](embedded-568871c6-17.tar.gz)

The seed-42 repeat at the same two revisions passed all 24 embedded cases with the same 14 exact field comparisons and ten concurrent-write checks per phase. Its 2.4 million measured operations took 1,748.67 seconds summed across Jolt cases and 50.88 seconds on the JVM. Other suites shared the host, and the two seeds were measured at different times. [Seed-42 receipts, process metrics, and comparison](embedded-568871c6-42.tar.gz)

JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` completed all 24 cases for each of three configurations. Each of the 144 phases passed the original validation and strict WAL checks. At seed 17, independently running the server on loopback reproduced the embedded field digests and operation counts in all 28 deterministic phases. The archive contains all 72 original receipts, their hashes and the process timing reports. [JVM captures](jvm-fc56446e.tar.gz)

| JVM configuration | Cases | Whole-run seconds | Peak resident bytes reported by `time -l` |
| --- | ---: | ---: | ---: |
| Embedded, seed 17 | 24 | 216.38 | 1,273,839,616 |
| Embedded, seed 42 | 24 | 130.05 | 1,406,189,568 |
| Separate server process, seed 17 | 24 | 756.34 | 3,282,452,480 |

Other suites ran concurrently. The remote peak covers the driver invocation.

## Ordered Datalog scans

The single-worker embedded workload E exceeded its 600-second warmup deadline on Jolt `95f3aef137e1517a1ec5d5bb84c68cbcb8a8e7ca`. Jolt `568871c6596677f3bd7dacb526b19bdfdd7c0d63` completed the original seed-17 warmup in 50.72 seconds and the 100,000 measured operations in 266.17 seconds. JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` took 3.26 and 16.88 seconds respectively. The complete Jolt process took 334.08 seconds with a 796,278,784-byte peak RSS. Other suites ran during these measurements.

Both engines performed 94,989 measured scans and 5,011 inserts. The original runner validated every ordered page, and all ten fields for all 15,011 final records matched. The warmup digest also matched across all 11,072 records. The prepared query now seeks the starting key in the attribute/value index and reads the requested cardinality-one fields together from the same snapshot. [Jolt case receipt](568871c6596677f3bd7dacb526b19bdfdd7c0d63-embedded-datalog-e-1-17.edn) · [JVM receipts](jvm-fc56446e.tar.gz)

## Generate and compare

For a single remote case, use a native project containing the checkout's
`src`, `benchmarks/ycsb-bench/src` and `benchmarks/host-control/src`.
Set `JOLT` to the executable and `DATALEVIN_DLMDB_LIBRARY` to the native
library. The original driver starts and stops its own server. A second
native process opens both closed phase stores and hashes every field in
application-key order. The eight-worker KV configuration shares one handle.
Eight-worker Datalog uses eight independent connections.

```sh
out=$(mktemp -d)
"$JOLT" "$parity/remote-case.cljc" run "$out/run.edn" "$jolt_sha" kv c 8 10000 20000 100000
"$JOLT" "$parity/remote-case.cljc" reopen "$out/run.edn" "$out/reopened.edn"
bb "$parity/range-compare.clj" "$out/reopened.edn" "$jvm_case_receipt" "$out/compared.edn"
```

Use the full source commit for `jolt_sha` and the same workload, worker
count and seed in the original JVM receipt. The retained stores are named
in `:database-directory` in the run report. The original JVM checkout can
run the same fixture with `clojure -M` and its benchmark classpath. Use
the JVM source commit for its `run` invocation.

Use a Jolt v0.8.33 project with the Jolt checkout's `src` and `benchmarks/ycsb-bench/src` on its classpath and set `DATALEVIN_DLMDB_LIBRARY`. For the JVM use the pinned upstream checkout and its benchmark classpath, including `benchmarks/host-control/src` and compiled Datalevin classes. Set `parity` to the absolute path of this directory. Use full 40-character engine commit SHAs and fresh output directories.

```sh
jolt "$parity/embedded/native.jolt" "$out/jolt" "$jolt_sha" 17 10000 100000 20000 1,8
clojure -M:jvm "$parity/reference.clj" "$out/jvm" "$jvm_sha" embedded 17 10000 100000 20000 1,8
bb "$parity/compare.clj" "$out/jolt" "$out/jvm" "$jolt_sha" "$jvm_sha" embedded 17 "$out/compared.edn"
```

To run the Jolt client and server in separate processes, append `remote` after `1,8` in the Jolt invocation. Set `JOLT` to the native executable and include `benchmarks/host-control/src` on the project classpath. For the original JVM server, change the JVM driver's `embedded` argument to `remote`. Pass `remote` to the comparison in both cases. The original workload uses independent remote Datalog handles by default. Each native case records the server PID, loopback port and JLT1 protocol and verifies a separate database for each phase.

For each phase the verifier checks the exact configuration, the original runner's validation, the completed operation totals, the expected record count including inserts, and acknowledged strict WAL durability. It compares complete field hashes for every single-worker workload and for read-only workload C at eight workers. Eight-worker write workloads can legally interleave updates to the same key. The report retains both observed field hashes and both operation counts for these cases. For workloads without inserts it also checks the deterministic operation mix.

The hash input iterates application keys in generator ordinal order. Each key is followed by the number of fields and the field values in storage order. Strings are UTF-8 with a four-byte big-endian byte length prefix. The field count is a four-byte big-endian integer.

The published YCSB generator produces ASCII keys. In a separate indexed Unicode range check, JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` returned zero rows between U+1F600 and U+E000 inclusive, with both keys present. Its unbounded result sort put U+1F600 first. Jolt's scalar predicates include both keys in that interval. The shared ordered-page fixture covers Unicode result sorting, tied keys, missing fields, and prepared reads after a write and reopen.
