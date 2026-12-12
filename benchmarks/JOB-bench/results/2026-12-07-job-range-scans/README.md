# Archived IMDb JOB controls

The [five-engine comparison](../2026-12-12-jank-simd/README.md) reuses these
December 6–7, 2026 results from the same 14-core Apple M4 Pro with 24 GiB
of RAM. The [suite summary](summary.json) includes memory measurements.
The [per-query table](per-query.csv) supplies the four comparison series.

| Engine | Time for 113 queries |
| --- | ---: |
| Jolt `b4480dfc` | 6.346 s |
| JVM Datalevin `fc56446e` | 49.081 s |
| PostgreSQL 18.6 | 172.430 s |
| SQLite 3.51.1 | ≥ 846.094 s |

SQLite hit the 60-second limit on nine queries, so the total is a lower
bound. Nine other queries produced different answers under SQLite's
default `LIKE` semantics.

The [jank collector](../../jank/benchmark.py) reads two files from
[captures.tar.gz](captures.tar.gz) to verify each pass.

- `replay/replayed-queries.edn` contains the original forms and their order.
- `replay/heldout/orders/reverse-b4480dfc-1/rows.ednl` contains the expected
  rows, matched by query name.

The [original report and supporting files](https://github.com/harismh/javelin/tree/d522c76d2cec89e24234f416a3f610a5a3343642/benchmarks/JOB-bench/results/2026-12-07-job-range-scans)
document the Jolt range scans, component timings and reproduction procedure.
