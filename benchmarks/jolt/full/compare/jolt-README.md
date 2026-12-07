# Immutable Jolt full JOB capture

[Jolt capture](jolt-rows.ednl) contains one EDN value per line. A header is
followed by 339 records in benchmark order, 113 for each of `:warm`,
`:retained-1`, and `:retained-2`. Each record contains its phase, original
query ID, elapsed nanoseconds, and the actual result rows. The elapsed
interval begins immediately before public `datalevin.core/q` and ends after
it returns. It includes query planning, native execution, and result
decoding. It excludes snapshot open, oracle validation, and capture output.

The capture used the 277,878,454-fact immutable IMDb snapshot and
Jolt v0.8.33 on macOS arm64. An initial REPL probe of original query q-2c
matched the empty oracle result. The three recorded passes ran serially
on one freshly opened handle afterwards. No filesystem cache was cleared.
All 339 results matched the frozen oracle, and the actual rows were identical
across the three passes. Each pass returned 108 nonempty and five empty
relations.

| Pass | Sum of public-query times (ms) |
| --- | ---: |
| Warm | 16,478.978 |
| Retained 1 | 10,024.861 |
| Retained 2 | 9,998.938 |

The sum of per-query medians across all three passes was 10,030.543 ms.
The sum of per-query medians across the two retained passes was
10,011.8995 ms. These sums exclude elapsed time between queries.

## Replay

Run from `benchmarks/jolt` with a new output path.

```sh
export DATALEVIN_DLMDB_LIBRARY=/path/to/libdlmdb.dylib
export DATALEVIN_JOLT_COLUMNS_LIBRARY=/path/to/final.dylib
jolt run full/compare/jolt-replay.clj \
  /path/to/imdb-columns-final /path/to/replayed-queries.edn \
  /path/to/full-oracle.edn /tmp/jolt-rows-replay.ednl
```

The same code can be driven in `jolt repl` by loading
`full/compare/jolt-replay.clj` and calling `jolt-replay/capture!` with
the same four paths. In either form a differing result is appended to
the capture before the driver raises and stops. A completed run prints
`:jolt-timing-window-finished true` and `:checked 339`. To recheck an
existing capture without rerunning any queries, load the driver in the
REPL and call `jolt-replay/verify-capture!` with the query corpus,
frozen oracle, and capture paths.

Input and capture fingerprints are SHA-256.

| File | SHA-256 |
| --- | --- |
| Original query corpus `replayed-queries.edn` | `4ea20542c371b529017b865dcc6603829cae259c51e074d3a810b3a30b3f24b1` |
| Frozen independent JVM oracle `full-oracle.edn` | `effe526eb16cd33e9d5d48aec23e8b86a7428aecf827ea008192acebce88cc05` |
| Immutable snapshot `catalog.tsv` | `66e63071c943696de9caaf2ec91f401549ba42b25cde8f2827a6dc8d340e525e` |
| Native library `final.dylib` | `471f3d352efc9ff13999abb11f5deb25bdb3488c52c0ca9c4c6a71c2807c6971` |
| Recorded `jolt-rows.ednl` | `d0468ca8b745f72bdab4baf8152dfc07603ae819aa70eee8193538578e482fe6` |
