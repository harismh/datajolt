# Transaction and transport cost evidence

This is a bounded analysis of the existing full Write and remote TPC-C receipts. It separates measured schedule time from process lifetime, logical write count from callback timing, and framed application bytes from unmeasured operating-system sync work. It does not attribute elapsed time to a single cause.

Full product source revisions: Write Jolt `bd49ca67be48f02ead76cfd67bdf131074da5148`, JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`; TPC-C W1/T1 Jolt `d5c3a1ff01ee4ff69dc9d349db3d2497d5b1565e`, JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`; TPC-C W2/T4 Jolt `bec3aca6c86ddb5c53fab4d20a455b1886408c8f`, JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. The bounded remote trace used Jolt v0.8.33 with source `41a4a13cf18aef56e6db63a8116f4c897a4e5808` and the same pinned JVM revision.

## Strict Write transaction shape

The original seed-42 Write runner reports completed writes and submitted requests separately. The measured pure Datalog case wrote 1,000,000 entity maps in 1,000 `d/transact!` requests (1,000 maps per request, four attributes each). Pure KV wrote 1,000,000 key/value puts in 1,000 batch requests. The mixed cases started from one million closed seed records and made 1,000,000 read/write requests: each KV request called `get-value` and submitted one `transact-kv` put; each Datalog request ran a local `d/q` and submitted one entity map through `d/transact!`. Every full mixed run reported 1,000,000 requests, writes and completions, and passed the original verifier and fresh-reopen samples.

All these captures use strict WAL. On the Jolt implementation, each mutating `wal/transact-growing` records a journal transaction and calls `append-record!`; strict durability calls `file/flush!` before the API operation returns or its asynchronous completion is delivered. A one-million-write mixed schedule therefore presents up to one million journal append/flush boundaries. The benchmark does not trace kernel `fsync` syscalls, flush duration, GC pauses, scheduler delay or LMDB page writeback, so those are possible costs, not measured causes. The effective KV environment options include `:nosync`; in these configurations the Datalevin WAL supplies the strict durability path.

| Schedule | Engine revision | Writes / requests | Measured seconds | Process wall / max RSS |
| --- | --- | ---: | ---: | ---: |
| Pure Datalog, batch 1,000, sync strict | JVM `fc56446e` | 1,000,000 / 1,000 | 7.92 | 16.55 s / 1,686,077,440 B |
| Pure Datalog, batch 1,000, sync strict | Jolt `bd49ca67` | 1,000,000 / 1,000 | 126.35 | 191.49 s / 3,644,194,816 B |
| Mixed Datalog, sync strict | JVM `fc56446e` | 1,000,000 / 1,000,000 | 300.82 | 319.24 s / 2,151,268,352 B |
| Mixed Datalog, sync strict | Jolt `bd49ca67` | 1,000,000 / 1,000,000 | 5,115.24 | 5,941.30 s / 4,794,859,520 B |
| Mixed KV, sync strict | JVM `fc56446e` | 1,000,000 / 1,000,000 | 237.96 | 265.17 s / 620,494,848 B |
| Mixed KV, sync strict | Jolt `bd49ca67` | 1,000,000 / 1,000,000 | 414.44 | 443.48 s / 428,195,840 B |
| Mixed KV, async strict | JVM `fc56446e` | 1,000,000 / 1,000,000 | 13.97 | 26.81 s / 1,436,729,344 B |
| Mixed KV, async strict | Jolt `bd49ca67` | 1,000,000 / 1,000,000 | 638.61 | 665.76 s / 479,182,848 B |

Async call latency is enqueue time, while completion latency spans through the callback. In the mixed async KV run, enqueue means were 0.004 ms JVM and 0.542 ms Jolt; completion means were 11.932 ms JVM and 547.992 ms Jolt. The gap is a queue/drain signal in this schedule, not a synchronous request latency. The two mixed KV runs each passed the original checks and matched all 48 reopened samples. Their complete paired reports and process logs are [sync](../../write/mixed-kv-sync-wal-strict-b1000-t1.tar.gz) and [async](../../write/mixed-kv-async-wal-strict-b1000-t1.tar.gz).

The pure Datalog and mixed Datalog receipts are [here](../../write/million-batch1000.json) and [here](../../write/mixed-million-bd49ca67.tar.gz). They ran alongside other correctness workloads. Whole-process RSS includes startup and verification, not only the timed interval.

### Counted strict-WAL flushes on a bounded public fixture

The Jolt v0.8.33 public Datalog API was run against two fresh strict-WAL stores with the same 64 entity maps. In one store, the maps were submitted as 64 separate `d/transact!` calls; in the other, as one 64-map call. I wrapped the actual Jolt `wal/append-record!` and `wal-file/flush!` vars only during the writes and verified all 64 entities after close/reopen. The individual path recorded 64 journal appends and 64 WAL flush calls; the batched path recorded one append and one flush call. The one-shot elapsed intervals were 138.432 ms and 7.831 ms respectively; this tiny single sample confirms the journal boundary count, not a stable throughput ratio. On this implementation `wal-file/flush!` calls the POSIX `fsync` FFI for strict mode. The capture did not separately trace kernel syscalls. [Raw counters and elapsed observations](wal-batch-trace.edn) · [Public fixture](wal-batch-trace.jolt).

## Remote TPC-C operation counts and latency

Both published remote schedules used independently seeded stores and passed the original accounting gates. The W1/T1 run made 10,000 measured transactions after 1,000 warmups. Its type counts were 4,433 New-Orders (4,384 committed, 49 expected rollbacks), 4,329 Payments, 430 Order-Status, 438 Delivery and 370 Stock-Level. W2/T4 had 4,517 New-Orders (4,473 committed, 44 rollbacks), 4,279 Payments, 417 Order-Status, 390 Delivery and 397 Stock-Level. These sum to the requested 10,000 transactions. The original transaction code uses one explicit transaction scope for New-Order, Payment, Order-Status and Delivery; Stock-Level is a read-only operation outside an explicit write scope. New-Order stages a header and per-line stock/order-line updates and intentionally aborts invalid-item cases.

| Schedule | Engine/revision | Measured phase | Client wall / RSS | Server wall / RSS |
| --- | --- | ---: | ---: | ---: |
| W1/T1, 1,000 warmups + 10,000 measured | JVM `fc56446e` | 76.41 s | 102.52 s / 852,426,752 B | 113.97 s / 1,112,965,120 B |
| W1/T1, same | Jolt `d5c3a1ff` | 1,856.61 s | 2,186.54 s / 2,026,668,032 B | 2,193.93 s / 958,251,008 B |
| W2/T4, 1,000 warmups per terminal + 10,000 shared measured | JVM `fc56446e` | 121.72 s | 184.54 s / 817,397,760 B | 199.01 s / 2,465,284,096 B |
| W2/T4, same | Jolt `bec3aca6` | 1,572.96 s | 2,309.03 s / 3,796,090,880 B | 2,311.36 s / 1,534,377,984 B |

The recorded mean New-Order latency was 342.04 ms Jolt vs 11.12 ms JVM for W1/T1 (4,433 calls), and 677.32 ms vs 56.73 ms for W2/T4 (4,517 calls). W2/T4 Stock-Level averaged 2,304.50 ms on Jolt and 14.48 ms on JVM (397 calls). Those per-class latencies identify expensive paths but do not isolate CPU, request round-trips, disk sync or contention. Both full runs shared the host with other work, and the W2/T4 schedule has four concurrent terminals while W1/T1 has one.

## Bounded public remote frame trace

The durable trace uses the public Datalevin API against fresh stores. Each client opened a remote connection, transacted two entities, received a report containing four tx-data datoms, queried two rows, and closed. The Jolt client counted public exchange operations and a loopback TCP relay counted complete frames and bytes. The pinned JVM run instrumented the upstream `datalevin.protocol/write-message-bf` in the original JVM server and client, so the encoded sizes include the actual frame headers and payloads; all client and server frame writes are recorded in [the raw trace](remote-jvm-frames.edn). The scripts are [Jolt client](remote-write-trace.jolt), [JVM client/server](remote-jvm-inproc-trace.clj), and [frame relay](frame_meter.py).

| Public trace | Client request frames / bytes | Server response frames / bytes | Total frame bytes | Acknowledged result |
| --- | ---: | ---: | ---: | --- |
| Jolt JLT1 | 6 / 509 B | 6 / 1,017 B | 1,526 B | 4 datoms, 2 rows |
| Pinned JVM protocol | 14 / 2,167 B | 14 / 4,625 B | 6,792 B | 4 datoms, 2 rows |

The Jolt exchange log lists login, open, transact, db, q and close once each. The JVM includes authentication and four `set-client-id` registrations for its connection pool, plus open, start-sampling, transaction, db-info, q, closed?, close and disconnect messages. This is one bounded fixture, not a per-TPC-C-transaction average; it shows a real lifecycle/request shape and relative framing only. The Jolt capture used v0.8.33 plus branch source `41a4a13cf18aef56e6db63a8116f4c897a4e5808`; the JVM capture used the pinned `fc56446e29e0384e4ce5e373c29b6c524c263255` source/classpath. The exact Jolt byte/frame counts are in [the capture](remote-jolt-frames.json) and operation/ack receipt [here](remote-jolt-client.edn); JVM outbound and response frame records are [here](remote-jvm-frames.edn).

### Replay notes

Use a fresh loopback store and strict-WAL grant for `remote-write-trace.jolt`, with `TRACE_URI` aimed through `frame_meter.py`. For JVM, run `remote-jvm-inproc-trace.clj` on the pinned JVM classpath with fresh `TRACE_ROOT`, `TRACE_PORT` and `TRACE_RESULT`; it starts and stops its own server. The original Write and TPC-C commands and their full process reports remain in their linked parity receipts. These observations justify checking operation coalescing, serialization volume, per-call query planning and WAL flush batching with targeted profilers; they do not alone identify or validate any optimization.

## CPU sample on the full default async Datalog mixed run

During the million-pair run at the same native Write revision, a one-second macOS stack sample at 10-ms intervals observed 82 snapshots per thread. The main thread was in a condition-variable wait in 50 snapshots. The native writing thread was inside DLMDB commit → environment sync → kernel `fsync` in 12 snapshots and was observed in indexed deletion and insertion in 11 and 10 snapshots, respectively. This sample identified the exact process by its open private store. It covers one interval with the original **default** durability policy. Stack observations indicate where threads spent sampled time. They do not count system calls or estimate kernel flush time for the strict schedule. [Complete captured stacks and runtime metadata](default-async-sample.txt.gz)
