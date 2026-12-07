# Jolt native regions on a matched IMDb filter

Jolt v0.8.33's static native region processed the same preloaded IMDb slice
**9.51× as fast** as the ordinary hinted Jolt loop in the shipped REPL.
The runtime reported the region as `:jit`. Production JOB submits its plan
to the C++ executor through Jolt FFI. The measured native-region speedup
applies to the experimental loop.

Jolt and JDK 25 also ran the same 113 frozen plans through a single C++
binary in **7.629 s** and **7.606 s**, respectively. [Matched foreign-call measurements](host-ffi/README.md)

## Matched kernel

Each pass tested the same 32,768 cast candidates, starting at entity
112,654,305. A row passed when its billing and role facts were present,
its role belonged to the actor domain, and its billing order was at most
five. Both Jolt lanes used the same preloaded `long[]` and `byte[]` inputs
and the same `long[]` output. A single macro generated the same typed
numeric body, with the native lane wrapping that body in
`jolt.native/native`. Each lane matched the same 3,114 ordered IDs per
pass, with checksum 350,833,736,452.

Medians are milliseconds for eight passes, from five retained samples per
lane after two warmup samples on an Apple M4 Pro, arm64 macOS 27.0.1.
The ordinary and native measurements alternated which ran first in each
pair. Every retained sample checked the total count and exact last output
prefix after stopping its timer. The C++ direct samples ran in a separate
process. [Raw capture](repl-capture.txt)

| Lane | Median ms | Transfer per pass |
| --- | ---: | --- |
| Ordinary hinted Jolt | 13.521 | Preloaded arrays |
| Jolt native region | 1.422 | Preloaded arrays |
| Input and output copy alone | 2.038 | 794,633 bytes in and 24,912 out |
| Jolt native region with the copy round trip | 3.442 | 794,633 bytes in and 24,912 out |
| C++ through Jolt FFI | 0.636 | Count returned |
| C++ through Jolt FFI with copied result | 0.694 | 24,912 bytes out |
| C++ direct | 0.626 | No copy |

The copy-only lane transferred the same arrays and previously computed
output prefix. The C++ controls used the mapped column representations and
a foreign output buffer, so the two preloaded Jolt lanes are the matched
compiler comparison. The experiment times warm filter batches and omits
slice setup, region compilation, query planning, and cold I/O.
[Probe source](../../../../../examples/jolt/full/mapped-filter/measure.clj)

## What the public JOB path runs

On the admitted transactional revision, `d/q` lowers the original Datalog
form to a query string. A Jolt FFI call passes the borrowed handle and that
string to `dtlv_bulk_query`. The exported C++ function creates and runs the
native plan and returns a result string, which Jolt decodes as EDN. The
timed JOB minima, reference filters, candidate loops and witnesses run in
that C++ implementation. The Jolt native region above runs in the probe.

Macroexpanding the actual declarations in the shipped REPL produced these
bindings. Both C symbols were exported by the measured JOB library.

```clojure
(def execute (jolt.ffi/__cfn "dtlv_bulk_query" [:pointer :string] :string))
(def open-txn (jolt.ffi/__cfn "dtlv_bulk_open_txn" [:pointer :uint :string] :pointer))
```

[Jolt lowering and FFI call](../../../../../src/datalevin/jolt/columns.jolt) ·
[Transactional handle](../../../../../src/datalevin/jolt/transactional_columns.jolt) ·
[C++ entry points](../../../../../examples/jolt/full/query.cpp)

## Reproduce

Run the following commands from the repository root with the shipped
executable and the original V1 IMDb column snapshot.

```sh
JOLT=/path/to/jolt examples/jolt/full/mapped-filter/run \
  /path/to/imdb-columns-final 12654303 32768

printf '%s\n' '(load-file "benchmarks/JOB-bench/results/2026-12-07-query-performance/compiler/ffi-expansion.clj")' |
  /path/to/jolt repl
```

The runtime executable SHA-256 was
`ac96e87fac5e49fa4b54e361bd9d7b7c462be12b25c9baa1ddd9fc30bbca6742`.
The V1 snapshot catalog SHA-256 was
`66e63071c943696de9caaf2ec91f401549ba42b25cde8f2827a6dc8d340e525e`.
