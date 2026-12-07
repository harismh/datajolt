# Published eight-worker remote KV/E

The original seed-17 configuration uses one shared KV handle with eight
read connections, 10,000 initial records per phase, 20,000 warmup
operations and 100,000 measurement operations. Each phase retains the
600,000 ms deadline and strict WAL. Jolt
`7d02df8280435c14856b1e77f404dff3812e962f` rejected the original
`:pool-size 8` option before the first phase.

At `109f5945a0cca1ed9e09d940d3bdceaa67969cba`, the same public remote
handle owns eight independently authenticated sockets for stateless KV reads
and an owner socket for writes and session-local prepared reads. The live
REPL check held eight read requests at the transport boundary simultaneously
and observed eight distinct streams. It also tested cleanup after partial
open, a server-side request error, a prepared read across a callback update,
and close/reopen. The original eight-worker Datalog C smoke already uses
eight independent one-socket handles and passed at the same revision.

## Native full replay

The original runner completed warmup and measurement in 23.844549 and
120.683680 seconds. The original phase checks passed and the server exited.
The client reopened and hashed both stores. A second native process
independently reopened them and checked every field against the seed-generated
initial inputs and the values captured at insert generation in the actual
worker threads. That audit checked all 10,999 warmup rows and 15,022
measurement rows.

The 20,000 warmup requests comprised 19,001 scans and 999 inserts. The
100,000 measured requests comprised 94,978 scans and 5,022 inserts. Each
phase satisfied the benchmark's page shape/order checks, complete record
validation and committed/durable WAL watermark equality. The comparison
allows the concurrent E operation mix and full-value digest to differ:
the timing of committed inserts changes which Zipf draws an executor
rejects and how many times it draws again. The separately verified
fixed-interleaving schedule is described in [request input parity](schedule-inputs.md).

## Replay

Use the original benchmark classpath for each runtime. From the native
source archive, run `range-process.py` with the Jolt executable, DLMDB
library, `range-eight-run.clj`, fresh output directory and source SHA.
Use `range-eight-audit.clj native.edn audit.edn` in a fresh native
process. From the pinned original JVM benchmark project, run
`clojure -M:jvm range-eight-jvm.clj jvm.edn JVM_SHA`.
Compare the two complete receipts with
`range-compare.clj native.edn jvm.edn comparison.edn`.

## Fresh JVM control and process limits

The independently launched pinned JVM
`fc56446e29e0384e4ce5e373c29b6c524c263255` completed the same original
warmup and measurement in 2.047569 and 5.373423 seconds. It produced
18,992 scans and 1,008 inserts in warmup and 94,996 scans and 5,004 inserts
in measurement. A local reopen after JVM server shutdown verified the
counts and hashed all fields. The first JVM audit selected a plain
database name where the server uses its hex encoding. The replay now
resolves the actual directory before opening any store.

| Resource | Native | JVM |
| --- | ---: | ---: |
| Client wall, launch through reopen audit | 178.03 s | 73.21 s |
| Client process sampled peak RSS | 379,731,968 B | 892,502,016 B |
| Server process sampled peak RSS | 310,214,656 B | 2,983,985,152 B |
| Server observed lifetime from RSS samples | 171.98 s | 54.05 s |
| Server accumulated CPU at last sample | 217.56 s | 72.48 s |

Native samples are about 1 second apart and JVM samples about 0.5 second.
The full native timing includes the insert-input capture for the separate
audit. Several benchmark processes used the same host.
[Paired comparison](range-e8-comparison.edn) · [All native fields](range-e8-audit.edn)
· [Separate process resources](range-e8-resources.json)
