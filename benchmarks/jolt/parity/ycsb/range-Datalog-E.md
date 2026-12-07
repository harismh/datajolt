# Separate-server Datalog range scans

The published one-worker E case starts with 10,000 records per phase, uses seed 17 and gives each phase 600 seconds. The measured schedule contains 94,989 ordered scans and 5,011 inserts. JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` ran a fresh warmup in 18.60 seconds and measurement in 67.43 seconds. Its independently reopened stores contained 11,072 and 15,011 records.

Jolt `9f2275ab091a8187015f1e87a241cd1e573401cb` completed warmup in 123.44 seconds and measurement in **467.83 seconds**. Both engines performed 94,989 measured scans and 5,011 inserts. Fresh processes independently reopened each phase's store. Both full-field hashes matched. The full Jolt client invocation took 639.81 seconds, including setup, both loads and verification. Its client and server peaked at 295,370,752 and 286,900,224 bytes of sampled RSS. The corresponding JVM invocation took 152.86 seconds and peaked at 890,159,104 and 2,998,976,512 bytes. RSS was sampled every second. [Both original reports, reopen digests and resource measurements](remote-datalog-e-1t-9f2275ab-fc56446e.tar.gz)

## Where the earlier runs stopped

Jolt `336d40d18ac4eee09e81651c29fad28fb0bfd2c2` exceeded the measured deadline. The two later attempts below also reached the measured deadline. Their closed databases were recovered from the benchmark's temporary directory. Each server log was the sole match within two seconds of its launch marker. A fresh Jolt process counted the records and hashed all ten fields in application-key order. The full warmup hash and each partial measurement hash matched the corresponding prefix of the independently reopened JVM store. [First run](remote-datalog-1t-336d40d1-fc56446e.json) · [Prefix hashes and timings](range-datalog-profile.edn)

| Jolt commit | Measured inserts persisted | Last persisted insert in the 100,000-operation JVM schedule | Client / server peak sampled RSS |
|---|---:|---:|---:|
| `109f5945a0cca1ed9e09d940d3bdceaa67969cba` | 3,284 | 65,092 | 266,240,000 / 244,645,888 B |
| `e908805243a3c4bd46344a759a2a71fe53ed4ab5` | 4,685 | 93,527 | 257,310,720 / 241,205,248 B |

The next insert in each original schedule was operation 65,185 and 93,540, respectively. Ordered scans between the two adjacent inserts leave no durable record of their individual completion. Other suites shared the host throughout.

## Storage and transport costs

The diagnostic reopened a full Datalog C store from Jolt `109f5945a0cca1ed9e09d940d3bdceaa67969cba` and issued 300 original prepared scans. It used 100 starting keys and page sizes of 1, 20 and 100. The 12,006 rows occupied 12,706,342 bytes on the ordinary protocol. On that commit, entity reads accounted for 1,067 of 1,421 ms inside the query executor. Reading large EDN values accounted for 816 ms. The counters are inclusive. [Stage observations](range-datalog-profile.edn)

On those same response bytes, the ordinary frame reader spent 304–319 ms checking EDN nesting. Searching the quoted spans in bulk reduced that portion to 20–28 ms. Jolt `e908805243a3c4bd46344a759a2a71fe53ed4ab5` contains that change. The decoded pages were identical in all four passes. [Wire format regression](range-wire.clj)

Jolt `9f2275ab091a8187015f1e87a241cd1e573401cb` can project singleton string fields from the stored namespaced entity map. The public query retains the ordinary EDN reader for other record shapes and resolves historical revisions before returning fields. The REPL alternated the two readers across eight passes on the same database and queries. The four ordinary-reader passes had a median of 1,059 ms and the four schema-aware passes had a median of 826 ms. Every returned row matched. These are local query timings. The measured remote workload also includes networking, client-side checks and inserts. [REPL control](range-datalog-storage.clj) · [Timings](range-datalog-profile.edn) · [Snapshot and reopen checks](range-datalog-history.clj)
