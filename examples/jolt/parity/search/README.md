# Standalone search parity

Jolt `56ecb3659b03244e4d9711abdc6eae9841d79061` and upstream JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` returned the same ordered URLs for every one of the 40,000 published TREC queries with one worker and again with eight workers. Each process reopened its own persisted search index. The input was the first 5,000 complete XML pages from the December 1, 2026 English Wikipedia dump. WikiExtractor 3.0.6 with `--no-templates` and the upstream filter of more than 500 text characters produced 3,344 articles. The full-corpus comparison is tracked on JOLT-43. [Upstream benchmark](../../../../benchmarks/search-bench/README.md)

| Input or output | SHA-256 |
| --- | --- |
| 3,344 articles, 75,342,927 JSONL bytes | `8348dc0ba70d13d5f039e019d4da3173f85213bd61cdfe5876aafcac251636e3` |
| 40,000 upstream queries in source order | `7741a4aee98300aaa5f6aaddf58701efe66796843a0436b0b5b85d2e251ece8f` |
| Ordered results on both Datalevin implementations, one and eight workers | `7563edd2331c9757fd45948bc77b2d7ae402ba375846f935d3b3c8b9ac5d60be` |
| Lucene 8.10.1, one worker, 40,000 ordered results | `bfaf40c99e4b70ccb833ed83a88c5a20dab203e61d9f04a88a6b6e821631f202` |

Jolt `90f281999fac91df380f9459bb9aa69c7edef0ab` and original JVM
`fc56446e29e0384e4ce5e373c29b6c524c263255` also ran the upstream
one-task-per-query scheduler on these reopened 3,344-article indexes.
All 40,000 ranked URL vectors matched at every fixed pool size from 1 to
12 and with the work-stealing pool, for 520,000 comparisons. The result
hash was the same at every pool size. [Per-pool counts, elapsed times and peak RSS](original-pools-90f28199-fc56446e.json)

Lucene used the upstream indexer, `ClassicAnalyzer` and a fresh `QueryParser` per query. Its ranking provides an independent comparison. During these correctness runs, the host also ran other benchmark suites. The elapsed seconds and peak resident bytes cover the whole process, including startup and writing each result.

| Engine | Index seconds | Index peak bytes | Query seconds, 1 worker | Query peak bytes, 1 worker | Query seconds, 8 workers | Query peak bytes, 8 workers |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Jolt v0.8.33, `56ecb365` | 58.83 | 563527680 | 54.35 | 334004224 | 20.27 | 494944256 |
| Datalevin JVM `fc56446e` | 12.63 | 1240203264 | 11.05 | 969031680 | 9.72 | 1069973504 |
| Lucene 8.10.1, driver from `fc56446e` | 3.84 | 331808768 | 28.28 | 784089088 | — | — |

## Replay an input

Use fresh index directories. Set `wiki` to a stream of JSON objects with the `url` and `text` fields. Set `queries` to the absolute path to the upstream `benchmarks/search-bench/data/queries40k.txt`. Point `DATALEVIN_DLMDB_LIBRARY` at the native DLMDB library. Run Jolt from this worktree's `examples/jolt` directory.

```sh
jolt parity/search/score-order.clj
jolt parity/search/replay.cljc index "$out/jolt-db" "$wiki"
jolt parity/search/replay.cljc query "$out/jolt-db" "$queries" "$out/jolt.ednl" 1
```

Set `replay` to the absolute path to this directory. From the pinned JVM checkout's `benchmarks/search-bench` directory, use its search dependencies and compiled Datalevin classes.

```sh
clojure -J--enable-native-access=ALL-UNNAMED -J--add-opens=java.base/java.nio=ALL-UNNAMED -J--add-opens=java.base/sun.nio.ch=ALL-UNNAMED -M "$replay/replay.cljc" index "$out/jvm-db" "$wiki"
clojure -J--enable-native-access=ALL-UNNAMED -J--add-opens=java.base/java.nio=ALL-UNNAMED -J--add-opens=java.base/sun.nio.ch=ALL-UNNAMED -M "$replay/replay.cljc" query "$out/jvm-db" "$queries" "$out/jvm.ednl" 1
python3 "$replay/compare.py" --jolt "$out/jolt.ednl" --jvm "$out/jvm.ednl" \
  --jolt-sha "$jolt_sha" --jvm-sha "$jvm_sha" --queries "$queries" --wiki "$wiki"
```

Pass the full 40-character engine SHAs. A thread count of 1 through 12 selects a fixed pool and 0 selects the work-stealing pool. The replay calls the upstream indexer and query scheduler. It observes each search result, checks repeated queries and writes the ranked URLs in input order after the query timer stops. Run the JVM replay with the commands above so that var calls can be observed. The reported query latency includes result capture. The verifier checks file lengths, URL order, top-ten size and duplicate URLs. For Lucene, use `lucene.clj index DIR WIKI` and `lucene.clj query DIR QUERIES OUTPUT` with the same JVM search dependencies.
