# Posting-block reuse in the first 40,000 TREC inputs

This sequential replay uses Jolt v0.8.33 and the original native
`90f281999fac91df380f9459bb9aa69c7edef0ab` index for the 3,344-article
Wikipedia subset. The 40,000 original inputs contain 39,989 distinct
query strings. All passes paired each input position with the complete
ordered URL vector from the original JVM
`fc56446e29e0384e4ce5e373c29b6c524c263255` one-worker oracle.
The public search result collection is inside the timer. Index open,
input and oracle parsing, and vector comparison are outside it.
The physical index copy lives in a private scratch directory.

## Timing

| ABBA pass | Seconds | Exact ordered vectors |
| --- | ---: | ---: |
| Original | 65.939 | 40,000 |
| Empty cache | 83.470 | 40,000 |
| Empty cache | 89.169 | 40,000 |
| Original | 71.645 | 40,000 |

The original and cache arms averaged 68.792 and 86.319 seconds
respectively. This cache increased elapsed time by 25.5% in the paired
replay. These times cover direct sequential public search on a shared
host. The published search runner also times executor scheduling
and other harness work.

## Cache scope

The replay hook replaces the existing lazy posting reader with the same
cursor bounds, block payload retrieval, and decode order. On a cache hit
it uses the previously decoded immutable vector. The key is the existing
eight-byte packed term and block-end document ID inside one postings DBI.
The cache is scoped to one fixed index and one pass. It retains at most
4,096 block vectors and 65,536 posting triples, using a least recently
used eviction order. The triple cap corresponds to 786,432 encoded
payload bytes. Decoded heap storage also includes vector and map object
overhead. Native fixture tests exercised access-order eviction, both entry
and tuple caps, and uncached decoding of oversized blocks.

The cursor still copies the encoded block on every access, including
hits. The tested hook adds packed key decoding and cache access while
omitting decoded tuple creation on hits. The separate counter passes
measure the actual block workload and savings without including their
instrumentation in the ABBA comparison.

## Observed reuse

The original first-pass order demanded **2,173,945 block reads** across
154,073 distinct keys. It decoded 48,666,385 triples from 583,996,620
payload bytes. Keeping the first read of each key would account for
1,837,665 triples and 22,051,980 payload bytes. Of the distinct keys,
95,155 occurred under multiple distinct input strings. In 1,796,897
reads, the input string differed from the string that first read that key.

The bounded cache recorded 1,255,260 hits, 918,685 misses, and 916,725
evictions. Its hit rate was 57.7% of block requests. It avoided decoding
23,509,683 triples, or 48.3% of the original triple decode count. It
retained at most 3,401 blocks and 65,536 triples. Each arm requested
the same total blocks and payload bytes. The copied index's SHA-256
matched before and after all six passes. The process reached 551,862,272
bytes peak RSS across timing, instrumentation and oracle data.
[Raw timing and counters](posting-results.ednl) · [Input and process provenance](posting-provenance.edn)

## Replay

Run `posting-replay.sh` with the frozen native project, frozen subset
index directory, original query file, original JVM one-worker oracle,
Jolt binary, and DLMDB library as arguments. The script clones the
index to scratch, runs the cache-bound fixture and six original-order
passes, and checks accounting and all 240,000 exact comparisons.
