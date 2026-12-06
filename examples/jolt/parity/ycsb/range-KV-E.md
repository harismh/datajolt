# Native remote KV/E range pages

The published seed-17 case uses one terminal, strict WAL, 10,000 initial
records in each phase, 20,000 warmup operations, and 100,000 measured
operations. Each phase retains the original 600,000 ms deadline. The
client invokes the original workload over a loopback URI and a separate
native server owns the database. The original Jolt
`336d40d18ac4eee09e81651c29fad28fb0bfd2c2` timed out in measurement.
The pinned JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` completed
measurement in 30.313 seconds.

## Access path and accounting

The original `get-first-n` implementation already seeks `:at-least`
in the DLMDB cursor and stops at the requested page limit. It performs
no server-side sorting. A REPL client and separate instrumented server
checked 100 pages at each of three limits (1, 20, 100) against exact
ordered rows from 10,000 generated application keys. The 300 requests
returned 12,100 rows with ten 100-byte fields each. The prior transport
moved 12,828,052 ASCII payload characters, spent 459.671 ms in cursor
traversal and KV decoding, 350.331 ms encoding and writing responses,
and 771.622 ms in the client's EDN depth scan alone. Client read
time overlaps server execution and transmission.

A first optional binary page format reduced the sample from 2,595 ms to
1,702 ms. The encoded string-page path further reduced work by copying
the key and value bytes while the cursor owns them, validating that
each value is a Nippy vector of strings, and decoding the fields once
on the client. The cursor closes before network transmission and never
hands out borrowed pointers. The same 300 pages took 1,197 ms, with
63.497 ms in cursor traversal and copying and 281.488 ms validating
and sending. There were 300 response frames and 12,756,052 bytes
including frame headers. [Scoped stage totals](range-profile.edn)

## Wire compatibility

Two peers can use the encoded page response when a KV client explicitly
requests it on a keyed string/data `get-first-n` operation. The request,
authentication and ordinary responses use the existing JLT1 framing.
A client that does not ask for encoded pages receives ordinary frames.
A compatible client also accepts ordinary responses from older servers.
Mixed values and pages that exceed the encoded size budget use ordinary
framing. The encoded response reader bounds the frame, rows, key lengths,
value lengths and field counts and accepts only the fixed string
vector grammar. The ordinary reader retains its existing depth and
size checks. The peer fixture covers both range directions, endpoint
and limit semantics, duplicate values, peer handle visibility, UTF-8
strings, binary keys and byte values, malformed input and fallback.

## Timed controls and replay

The decoded-page transport at `655b7e7b5e8313564a506d2c5c4a60f6d1b5b1a1`
completed all 100,000 measurement operations in 575.920744 seconds.
The original runner completed validation and closed the server. The audit
wrapper then passed a vector to the embedded scalar prepared get and
exited with a type error. A separate, corrected process reopened both
retained stores and verified all ten fields of all 11,072 warmup and
15,011 measured records against the original JVM digests. The earlier
transport revision still had one warmup input difference, independently
isolated and corrected by the numerical scheduler check.
[Decoded-page receipt](range-jlp1-control.edn) · [Input parity](schedule-inputs.md)

Run from a fresh matching source archive with Jolt v0.8.33, the benchmark
namespace and `benchmarks/host-control/src` on the project classpath, and
`DATALEVIN_DLMDB_LIBRARY` and `JOLT` pointing to the native binaries.
`range-run.clj` takes an output path and exact source revision. It uses
the original runner and retains the two stores solely for auditing after
server shutdown. It writes an intermediate receipt before reopening.
`range-compare.clj` takes the native receipt, original JVM receipt, and
comparison output path. `range-reopen.clj` can separately audit the
retained stores if the timed process has already exited.

The encoded-page transport at
`693aff025fb1a601b4f5874ac6e2780041b7a0db` completed the original 100,000
measurement operations in **414.382494 seconds** with the corrected
seed-17 request schedule. The entire timed client process ran for
587.02 seconds and reached 285,999,104 bytes peak RSS. The original
runner completed both phases, checked the stores and shut down the
separate server. Its timed wrapper had the same post-close audit
argument error. The independent corrected audit reopened the actual
two stores and matched both JVM digests across all ten fields of
all 11,072 warmup and 15,011 measured records. The final archived
quota-fallback build passed the real peer fixture. The corrected
combined runner passed a separate small original case through shutdown
and reopen. [Full encoded-page receipt](range-jlp2-full.edn)
