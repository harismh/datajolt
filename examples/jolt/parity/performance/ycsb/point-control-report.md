# Prepared point reads on native remote KV/C

Jolt Datalevin `109f5945a0cca1ed9e09d940d3bdceaa67969cba` and Jolt
v0.8.33 ran the controls against a separate authenticated native server.
The store contained the original seed-17 initial dataset of 10,000 keys
and ten 100-byte fields per key. Each control used the original KV/C
read operation mix, worker seeds, application keys and scrambled Zipf
sampler. Each arm reused the same 5,000-key schedule, in the same order
within each worker. Cross-worker request arrival order could vary.
Every field of every response matched its seed-generated value.

The original prepared arm used the same `prepare-get-value` and scalar
`execute-prepared` call as KV/C. The other arm used public `get-value`
with the same DBI and key/value types. Each worker configuration
established the original handle topology before timing, and all arms
within that configuration shared that handle. Preparation and warmup
were outside the timed passes.

| Workers | Prepared passes, ms | Public passes, ms | Prepared peak in-flight | Public peak in-flight |
| --- | ---: | ---: | ---: | ---: |
| 1 | 3,982.129 / 4,340.539 | 4,064.967 / 5,156.627 | 1 | 1 |
| 8 | 3,920.900 / 2,855.077 | 581.660 / 522.221 | 1 | 8 |

The wall samples were uninstrumented ABBA. Eight-worker p95 ranged
from 16.28 to 19.98 ms on the prepared path and 2.18 to 2.28 ms on
the public path. The diagnostic passes had 1,000 requests per arm.
The original prepared path used one socket regardless of worker count.
Public reads used all eight sockets with eight requests in flight in
the eight-worker diagnostic. Both used one socket for a single worker.
[Uninstrumented samples and socket counts](point-control-abba.ednl)

## Same public request with one in flight

A separate run interleaved the same eight-worker public API with and
without a client-side gate that allows one public request at a time.
The gated arm still used all eight sockets over the run. It sent the
same requests, returned the same values, and changed peak in-flight
requests from eight to one. The 5,000-request passes took
2,884.910–3,170.610 ms with the gate and 621.745–689.360 ms without it.
Serializing the same public request brought its throughput close to
the original prepared path.

The request frame averaged 72.9 bytes for prepared requests and
93.9 bytes for public requests. Both responses occupied exactly 1,048
bytes per request, including framing. In the eight-worker diagnostic,
the aggregate client request serialization time before frame emission
was 40.326 ms for 1,000 prepared requests and 46.820 ms for public
requests. EDN parsing took 27.430 and 32.288 ms, respectively. The
gated public arm used exactly the same request and response byte totals
as concurrent public reads. Diagnostic durations sum intervals across
threads, include instrumentation overhead and may overlap each other.
They do not represent isolated CPU time. The gate changes concurrency
without changing the wire representation.
[Serialization gate and client codec diagnostics](point-control-serialization.ednl)

## Replay

Run `point-control.sh` with the Jolt worktree, Jolt executable, and
DLMDB library as its first three arguments. The default fourth argument,
`ab`, runs the prepared/public ABBA and separate diagnostics.
Use `diagnostic` for the gated public comparison and codec detail.
The driver archives the exact production revision, operates from
scratch, and prints the receipt directory. This is a controlled KV/C
prefix replay. The full original benchmark timings and JVM channel
counts are separate checks.
