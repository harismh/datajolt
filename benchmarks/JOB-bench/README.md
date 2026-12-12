# IMDb Join Order Benchmark

Javelin runs the 113 Datalog translations of the [Join Order Benchmark](https://github.com/gregrahn/join-order-benchmark)
on a read-only IMDb snapshot. The [original SQL queries](https://github.com/harismh/javelin/tree/d522c76d2cec89e24234f416a3f610a5a3343642/benchmarks/JOB-bench/queries)
come from the workload described by Viktor Leis et al. in
[How Good Are Query Optimizers, Really?](https://www.vldb.org/pvldb/vol9/p204-leis.pdf).

- [Javelin and PostgreSQL 18.6](results/2026-12-12-paired/README.md) compares
  eight measured passes per engine under two run orders. The
  [family](results/2026-12-12-paired/job-family-latency.svg) and
  [per-query](results/2026-12-12-paired/job-query-latency.svg) charts include
  the saved results for Datalevin and SQLite.
- [SIMD results](results/2026-12-12-jank-simd/README.md) compare three
  jank builds to isolate the effect of vectorized filters and joins.
- [First jank measurements](results/2026-12-12-jank/README.md) trace the
  effect of pruning candidates before decoding strings.
- [Archived controls](results/2026-12-07-job-range-scans/README.md) include
  the earlier measurements, query order and reference answers.

The reports include commands to verify the saved runs offline.
For a small correctness check, run [`script/test-jank`](../../script/test-jank)
from the repository root. It uses [local fixtures](../../test/reference/job/fixtures.edn).

## IMDb snapshot

A full run requires an external copy of the original transactional DLMDB
store. The 21 tables from the [May 2013 IMDb dataset](https://event.cwi.nl/da/job/imdb.tgz)
were loaded in separate transactions, yielding **277,878,454 facts at
revision 21**. The [historical loader instructions](https://github.com/harismh/javelin/blob/d522c76d2cec89e24234f416a3f610a5a3343642/benchmarks/jolt/parity/transactional-job/README.md)
document the import. The [collector](jank/benchmark.py) checks the exact
`data.mdb` SHA-256 before and after the run. A fresh import can have
the same data with a different file hash.

```text
c94f406b3eba212ad1da900b839ccb7f8ad980f336034dd7e13a9364716645b4
```

## Run Javelin and PostgreSQL

The [paired benchmark instructions](results/2026-12-12-paired/README.md#rerun-the-comparison)
cover the private PostgreSQL cluster, query verification and the shared
100 ms memory sampler.

## Run Javelin alone

The [runner](jank/job_bench.jank) prepares one temporary copy of the
archived database before timing starts. It replaces the store header and
the 21 column catalog identifiers, leaving all column values, bitmaps and
string pools intact. Allow 3.3 GiB of temporary disk space. The collector
checks both file hashes before and after the timed passes and records the
copy's hash as `prepared_sha256`.

Follow the [build guide](../../examples/jank/README.md) and set `JOB_STORE`
to the directory containing the matching `data.mdb`. Run from the repository
root with a new output directory.

```sh
script/build-jank-dlmdb
script/build-jank-job
out=$(mktemp -d)/job
python3 benchmarks/JOB-bench/jank/benchmark.py "$out" \
  --store "$JOB_STORE" --binary target/jank/job/job-bench --runs 8 --prime
```

The runner times each query through collection of
its rows. The collector checks the priming pass and every timed answer,
then checks that the archived results cover the same queries. The charts
compare Javelin with Datalevin, SQLite and the single archived
PostgreSQL pass.
To draw the charts with Matplotlib, run
`python3 benchmarks/JOB-bench/jank/render.py "$out"`.
