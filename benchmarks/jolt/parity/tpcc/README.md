# TPC-C-derived Datalevin replay

The canonical one-warehouse, seed-42 input has 599,411 rows and 5,702,172 facts. Native Jolt `3a41f0d1c863957f0c24bbf00204d6913cc13822` and original JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` both persisted all nine tables under strict fsync WAL and reopened with identical counts. Both original `load-table!` definitions consumed the same frozen source rows. The native run used 164.25 seconds and 3,790,422,016 bytes maximum RSS. The JVM used 19.63 seconds and 3,163,095,040 bytes maximum RSS. These are single correctness runs with a 16,384 MiB initial map; time includes loading, counts, close and reopen. [Warehouse receipt](warehouse-receipt.json)

Both runtimes separately generated all nine complete input files byte-for-byte. Jolt uses the JDK Fisher–Yates swaps directly where the JVM calls its two-argument `Collections.shuffle`. A bounded fixture also compares five original transaction handlers, including a staged invalid item that is rolled back, exact response payloads and a post-reopen order lookup. The fixture freezes the clock used to write timestamp strings. [Handler receipt](handler-rows.edn)

Native Jolt `4427ad7b` adds independently closeable local terminal connections over one synchronized DLMDB environment. The upstream workload card JOLT-44 separately tracks the full measured schedules, terminal configurations and client/server transport.

## Replay

The original benchmark project's `-X:datalevin-db` and `-X:verify` aliases ran in separate processes on Jolt `bec3aca6c86ddb5c53fab4d20a455b1886408c8f` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. Each generated a complete one-warehouse seed with the published 100,000 MiB map reservation. Both verifiers reconstructed all 599,411 rows, reported zero reference errors and matched all nine table fingerprints. The Jolt benchmark alias and a separate native server driven from the project REPL also passed 20-transaction controls on independent seed copies. [Original CLI reports and process measurements](original-cli-bec3aca6-fc56446e.tar.gz)

Use the compiled JVM source checkout at `fc56446e29e0384e4ce5e373c29b6c524c263255`, its classpath, Jolt v0.8.33 and the DLMDB library. Use a fresh output directory. Each phase starts actual REPL processes. The driver phase clones each engine's closed warehouse so the seed can be reused.

```sh
export DATALEVIN_DLMDB_LIBRARY=/absolute/path/to/libdlmdb
for phase in input handlers warehouse driver; do
  python3 benchmarks/jolt/parity/tpcc/replay.py --phase "$phase" \
    --jolt /absolute/path/to/jolt --jvm-root /absolute/path/to/upstream \
    --jvm-cp /absolute/path/to/jvm.cp --output /absolute/path/to/capture
done
```

The driver defaults to the documented four-terminal, 1,000 warmup transactions per terminal and 100,000 measured transactions. It runs the original transaction selection, terminal workers and order/Payment accounting checks. Both engines bypass the optional macOS media-daemon controls in this functional replay. The upstream runner also supports one terminal and client/server mode. [Original driver and instructions](https://github.com/datalevin/datalevin/tree/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/tpcc-bench)

## Full embedded four-terminal workload

Jolt `a79cd3e29c71d4b71ada46227cd338b921e46e21` and JVM
`fc56446e29e0384e4ce5e373c29b6c524c263255` each ran the original seeded driver against its own reopened warehouse. Both performed 1,000 warmups per terminal and 100,000 measured transactions. Both produced 45,173 NewOrders, 44,714 committed and 459 rolled back. The district next-order ID, total order count and Payment accounting checks passed in both engines. The two receipts include the original payment counts and sums for each district. [Jolt report](a79cd3e2-4-terminal.edn) · [JVM report](fc56446e-4-terminal.edn) · [Comparison](check-driver.clj)

| Engine and revision | Measured schedule | Process peak RSS |
| --- | ---: | ---: |
| Native Jolt `a79cd3e29c71d4b71ada46227cd338b921e46e21` | 1,192.90 s | 6,392,823,808 B |
| JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` | 76.99 s | Unmeasured |

Other parity runs were active during both captures. The driver accepted these as correctness runs. JOLT-44 separately tracks the single-terminal configuration and client/server transport.

The single-terminal default also passed on fresh warehouse clones. One terminal ran 1,000 warmups followed by 100,000 measured transactions and all original accounting gates. Both Jolt `a79cd3e29c71d4b71ada46227cd338b921e46e21` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` counted 45,150 NewOrders, 44,701 commits and 449 expected rollbacks. The native schedule took 972.44 s and the JVM schedule 123.49 s. Whole-process maximum RSS was 6,296,420,352 and 1,149,353,984 bytes respectively. Other parity work shared the host. Each engine passed the same full district payment and customer-payment comparisons as the four-terminal mode. Use `--threads 1` in a fresh capture directory to replay. JOLT-62 tracks the remaining client/server dependency. [Native single-terminal report](a79cd3e2-1-terminal.edn) · [JVM single-terminal report](fc56446e-1-terminal.edn)

## Published 10,000-transaction reference-model controls

The original benchmark also specifies one warehouse with one terminal and two warehouses with four terminals. Each terminal runs 1,000 warmups before the shared 10,000 measured transactions. The one-warehouse embedded Jolt result at `a79cd3e29c71d4b71ada46227cd338b921e46e21` matched both embedded and separate-server JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. All three passed the original invariants and matched the counts of each transaction class and each district's payment counts and amounts. They counted 4,433 NewOrders and 49 expected rollbacks. The measured phase took 133.91 s on embedded Jolt, 24.00 s on embedded JVM and 76.41 s on the JVM client/server pair. [Driver outputs, comparisons, and per-process resource reports](reference-controls-a79cd3e2-fc56446e.tar.gz)

Both engines loaded all 1,098,600 rows of the two-warehouse seed through the original generator and loader. Loading took 531.76 s on Jolt and 131.80 s on the JVM. Embedded Jolt `a79cd3e29c71d4b71ada46227cd338b921e46e21` then matched both the embedded and separate-server schedules on JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. The four terminals recorded 4,473 NewOrder commits and 44 expected rollbacks. All five transaction counts and the payment counts and amounts across all 20 districts matched. The measured native phase took 672.54 s. The JVM measured 18.55 s embedded and 121.72 s over its own server. These runs shared the host. [Native two-warehouse driver result](a79cd3e2-2-warehouse.edn) · [JVM results and resource reports](reference-controls-a79cd3e2-fc56446e.tar.gz)

The original seed verifier reconstructed all 599,411 rows of the closed one-warehouse store and all 1,098,600 rows of the closed two-warehouse store on Jolt `79dbcf8d40724425d9bc8ee0b5f6e126425c0eda` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. All nine per-table row counts and fingerprints matched each runtime's independently generated seed-42 reference and each other at both sizes. Both reported zero reference errors. The two-warehouse verification used 2,021.24 s and 3,291,136,000 B peak RSS on Jolt, and 1,353.34 s and 2,323,824,640 B on the JVM. [One-warehouse fingerprints](seed-1-79dbcf8d-fc56446e.json) · [Two-warehouse fingerprints](seed-2-79dbcf8d-fc56446e.json)

Native client/server Jolt `336d40d18ac4eee09e81651c29fad28fb0bfd2c2` reached its 300-second read timeout in the first transaction on the full one-warehouse seed. The archive includes the failed run and its resource measurements. The application uses an authenticated JLT1 connection to a separate native process. [Published reference-model settings](https://github.com/datalevin/datalevin/tree/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/tpcc-bench#measured-results)

### Separate native and JVM servers

The one-warehouse, one-terminal run completed on Jolt `d5c3a1ff01ee4ff69dc9d349db3d2497d5b1565e` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. Each client connected to its own server and ran 1,000 warmups and 10,000 measured transactions. Both drivers counted 4,384 committed NewOrders and 49 expected rollbacks. All five transaction counts, district payment counts and amounts, and original accounting checks matched. [Original reports, strict comparison and per-process measurements](remote-d5c3a1ff-fc56446e-w1-t1-10000.tar.gz)

| Engine | Measured transactions, seconds | Client maximum RSS, bytes | Server maximum RSS, bytes |
| --- | ---: | ---: | ---: |
| Jolt `d5c3a1ff` | 1,856.61 | 2,026,668,032 | 958,251,008 |
| JVM `fc56446e` | 76.41 | 852,426,752 | 1,112,965,120 |

Both runs shared the host with other parity work. Each RSS figure covers the lifetime of one process.

The two-warehouse, four-terminal schedule also completed from fresh, closed seeds on separate servers. Each terminal ran 1,000 warmups before the four terminals shared the 10,000 measured transactions. All five transaction counts matched, including 4,473 committed NewOrders and 44 expected rollbacks. Both drivers verified their order and payment invariants, and their counts and amounts agreed across all 20 districts. [Original reports, comparison and process measurements](remote-bec3aca6-fc56446e-w2-t4-10000.tar.gz)

| Engine | Measured transactions, seconds | Client maximum RSS, bytes | Server maximum RSS, bytes |
| --- | ---: | ---: | ---: |
| Jolt `bec3aca6c86ddb5c53fab4d20a455b1886408c8f` | 1,572.96 | 3,796,090,880 | 1,534,377,984 |
| JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` | 121.72 | 817,397,760 | 2,465,284,096 |

For the 100,000-transaction, four-terminal remote reference, the original JVM server returned `DB resized` with its default reopen map reservation. A fresh server using the original `datalevin.constants/*init-db-size*` setting at 16,384 MiB completed the same workload in 1,766.96 measured seconds. Its 44,714 NewOrder commits, 459 rollbacks and full district accounting matched the original embedded JVM control. The archive includes both attempts and the server-side map check. [Original JVM remote runs](remote-jvm-fc56446e-w1-t4-100000.tar.gz)
