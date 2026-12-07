# Jolt and JDK calls into the same JOB executor

This host control calls the exact same C++ JOB executor from Jolt v0.8.33
and Clojure on JDK 25 Foreign Function & Memory. It holds the 113 physical
plans, process read order, immutable V2 snapshot, native library and
returned strings constant. It measures calls to the frozen C++ plans.
The upstream JVM Datalevin benchmark starts at public `d/q` and executes
its own planner and storage operators.

## Results

The mean of four retained passes per host was **7.629 s for Jolt** and
**7.606 s for JDK 25 FFM**. The native clock accounted for more than
99.9% of the measured time on each host. Relative to that clock, the
outer clock accumulated 1.03 ms per 113-query pass on Jolt and 7.12 ms
on JDK. The entire difference is small compared with native execution,
and this control gives no evidence that foreign-call overhead explains
the seconds-scale upstream comparison.

| Process order | Host | Warmup (s) | Retained 1 (s) | Retained 2 (s) | Outside C++ clock, retained 1 / 2 (ms) |
| ---: | --- | ---: | ---: | ---: | ---: |
| 1 | Jolt | 13.369 | 7.618 | 7.632 | 1.241 / 1.168 |
| 2 | JDK | 8.801 | 7.598 | 7.610 | 8.237 / 6.975 |
| 3 | JDK | 8.803 | 7.618 | 7.599 | 6.997 / 6.255 |
| 4 | Jolt | 8.836 | 7.628 | 7.639 | 0.823 / 0.884 |

All 1,356 calls matched the saved relations and every pass returned the
same ordered sequence of raw reply strings. The SHA-256 of the
ordered query IDs and reply strings was
`78e93351a9e0ed1d955a2635274d7f7de564e24063dd9940c805898620d8efbe`.
The first process had the longest warmup. OS page caches were left as
found across processes. The host comparison uses retained passes on the
same open handle in each process.

[Per-pass clocks](per-pass.csv) · [All per-query clocks and replies](per-query.csv) · [Verification log](verification.txt)

## What was timed

One shared Clojure driver preloads the physical plan strings. Every timed
call includes UTF-8 input conversion, one call to `dtlv_bulk_query` and
conversion of the returned C string to a host string. The C++ library
records a separate elapsed time inside that entry point. The outer clock
minus the native clock is the elapsed boundary difference, which includes
host and timer work as well as marshalling. It is a diagnostic difference
between clocks rather than a direct measurement of marshalling alone.

Parsing and planning the original query, opening the snapshot, resets and
reads of the native clock, EDN parsing, oracle checks and printing all run
outside the timer. Each call verifies exactly one C++ entry. Across the
serial Jolt, JDK, JDK, Jolt process sequence, each process opens one handle
and runs one warmup and two retained passes on that handle. All answer
relations are checked against the frozen upstream JVM rows and all
decoded return strings are compared across processes and passes.

Jolt uses the same typed `columns/execute` foreign binding as production.
The JDK control uses a Java 25 downcall handle with the same signature,
a confined arena for the UTF-8 plan, and synchronous result string
conversion. Neither host parses the EDN during the timed call.

## Reproduce

This run used Temurin 25.0.4.1 and Jolt v0.8.33 on an Apple M4 Pro with
arm64 macOS 27.0.1. The driver needs Jolt v0.8.33, JDK 25, Clojure 1.12.5
and its `spec.alpha` and `core.specs.alpha` jars. Set the following environment variables.

- `JOLT` for the shipped Jolt executable
- `JOLT_PROJECT` for the `f803c0fa` port's `examples/jolt` project
- `CLOJURE_CP` for the three Clojure jars on the JDK classpath
- `DATALEVIN_JOLT_COLUMNS_LIBRARY` for the clock-enabled `f803c0fa` library
- `DATALEVIN_DLMDB_LIBRARY` for the DLMDB dependency used to build that library
- `JOB_STORE` for the full IMDb immutable `imdb-columns-mixed-v2` directory
- `JOB_ROWS` for the frozen original `replayed-jvm.edn` oracle

The [benchmark capture](../../captures.tar.gz) contains the clock
instrumentation and the frozen Datalog forms and result oracle under
`replay/`. To rebuild the library, apply `replay/instrument.py` to
`examples/jolt/full/query.cpp` in a disposable `f803c0fa` checkout, then
build that checkout with
`examples/jolt/parity/transactional-job/build.sh` and the matching
`DLMDB_INCLUDE_DIR` and `DATALEVIN_DLMDB_LIBRARY`.

The exact wire strings are in [wires.edn](wires.edn). To regenerate them,
supply `JOB_FORMS` pointing to `replayed-queries.edn` and run `./run freeze`
from this directory. The freeze records one plan per form from
`columns/execute-in` and supplies an oracle reply without using the native
query entry point. To replay all four processes, run

```sh
python3 replay.py /path/to/new/control-results
```

| Input | SHA-256 |
| --- | --- |
| Clock-enabled dylib | `31bcb5c20ebb9619483f37c592b3007b6d013cd0e64f5bf622fb06abb5de2a4e` |
| Immutable V2 snapshot catalog | `5870f4f835ab8430e968a724aec1637600e44d07f9eb96eb69a4f63d13c2f22a` |
| Frozen original forms | `4ea20542c371b529017b865dcc6603829cae259c51e074d3a810b3a30b3f24b1` |
| Frozen JVM result relations | `effe526eb16cd33e9d5d48aec23e8b86a7428aecf827ea008192acebce88cc05` |
| Frozen Jolt wire plans | `a2de3713ea8695a76fa1691c1e8eb7d8a9a58b8b4e436f7f0809d14ce549f783` |
