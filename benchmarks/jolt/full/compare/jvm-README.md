# Original JVM JOB row capture

`jvm-rows.ednl` contains the actual rows and elapsed nanoseconds returned by
public upstream JVM `datalevin.core/q` for every original JOB query. The
capture used upstream revision
`fc56446e29e0384e4ce5e373c29b6c524c263255` and the already-populated database
at `/private/tmp/dtlv-dec06-bench-3o9oai1g/upstream-job-db`. It did not import
or modify that database.

The capture was run by `jvm-capture.py`, which starts `java ... clojure.main`
with no script arguments, sends a `load-file` form through stdin, and executes
inside the real Clojure REPL. The script uses the original JOB namespace's
ordered `job/queries` and public `d/q`. Before writing each result it compares
the complete returned row vector with the corresponding case in the original
`correct-results-test`. Empty results are written as `:rows []` too.
Before this timed capture, a separate fresh-connection live probe checked
nonempty `q-1a` and empty `q-2c` against those assertions; it returned
`{:q-1a 1, :q-2c 0}`.

Each record contains `:phase`, `:seed`, `:query`, `:elapsed-ns`, and `:rows`.
The query ID is the original `q-` suffix (for example, `"10a"`). The metadata
record documents cache policy. All three phases used `query/*cache?* false`
and cleared the plan cache before every query; reservoir seeds were 397 for
`:warm`, 397 for `:retained-1`, and 396 for `:retained-2`. Each phase has 113
unique queries, including five empty-result queries.

The captured sums of query elapsed time were:

| Phase | Seed | Query count | Empty results | Total query time |
| --- | ---: | ---: | ---: | ---: |
| `:warm` | 397 | 113 | 5 | 37.434 s |
| `:retained-1` | 397 | 113 | 5 | 32.851 s |
| `:retained-2` | 396 | 113 | 5 | 33.234 s |

The exact ordered vector of all 113 `[query-id query-form]` pairs was also
compared structurally against `replayed-queries.edn` in a separate short JVM
REPL. It matched exactly (`JVM-PROVENANCE-PASSED 113 ordered query forms
equal`). This is a provenance check only; it does not access the database or
rerun timings.

## Reproduce

First run the short public-query probe on its own connection. It verifies a
nonempty and empty original assertion before the timed run:

```sh
PYTHONDONTWRITEBYTECODE=1 python3 benchmarks/jolt/full/compare/jvm-capture.py \
  --upstream /path/to/upstream-fc56446e \
  --database /path/to/populated-upstream-job-db \
  --probe
```

Then capture all three phases on a fresh connection. Use a fresh output path;
the runner refuses to overwrite an existing capture. The pinned upstream
checkout must have its `.cpcache` classpath and JVM option files.

```sh
PYTHONDONTWRITEBYTECODE=1 python3 benchmarks/jolt/full/compare/jvm-capture.py \
  --upstream /path/to/upstream-fc56446e \
  --database /path/to/populated-upstream-job-db \
  --jvm-cp /path/to/upstream/benchmarks/JOB-bench/.cpcache/3756150955.cp \
  --output /path/to/fresh/jvm-rows.ednl
```

`--jvm-cp` is optional when the checkout has exactly one `*.cp` cache entry;
when supplied, the runner uses the matching `*.jvm` options file.

To verify only the ordered source vector, without opening the database:

```sh
PYTHONDONTWRITEBYTECODE=1 python3 benchmarks/jolt/full/compare/jvm-capture.py \
  --upstream /path/to/upstream-fc56446e \
  --verify-query-vector /path/to/replayed-queries.edn
```
