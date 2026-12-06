# Search costs on 3,344 articles

On the same reopened 3,344-document Wikipedia subset and the original 40,000 TREC inputs, a single worker took 95.30 s in Jolt Datalevin `90f281999fac91df380f9459bb9aa69c7edef0ab` and 4.02 s in JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255`. Eight workers took 63.45 and 3.63 s. The timed public workload observed and checked the full ranked URL vector. All 520,000 paired results matched over 13 pool modes. [Pool times and peak memory](../../search/original-pools-90f28199-fc56446e.json)

We replayed the first 80 original inputs twice in one engine object, then repeated the original query `how to be a good kisser` 80 times. Separate runs measured elapsed time and counted work. All 480 paired result vectors matched exactly, including every URL in order.

| 80 calls in one engine | Jolt ms | JVM ms | Native WAND calls | Native posting blocks decoded | Native posting triples decoded | JVM raw-ranker calls |
|---|---:|---:|---:|---:|---:|---:|
| First 80 inputs | 385.11 | 137.28 | 72 | 3,159 | 61,408 | 72 |
| Same 80 again | 107.96 | 6.19 | 72 | 3,159 | 61,408 | 0 |
| Same hot query 80 times | 253.76 | 7.53 | 80 | 2,320 | 180,960 | 1 |

The JVM caches ranked results along with reusable term data in a 10,000-entry LRU. Native Jolt redecodes a posting block into triples and reruns its WAND scorer whenever prior filters leave matching terms. JVM per-calling-thread allocations in an additional pass were 8,036,352 bytes for the first 80 inputs and 1,440,984 for the same 80 again. This allocation measurement excludes other threads. The native work counters measure decoded triples, without an assumed managed byte size. [Native block reader and rank call](../../../../../src/datalevin/jolt/search.jolt) · [Original JVM caches](../../../../../src/datalevin/search.clj) · [Complete observed rows and counters](subset-probe.tar.gz)

The original stream has 39,989 unique strings in 40,000 inputs. Across different query texts, 95,155 distinct posting blocks were reused. A fixed-index LRU retaining up to 4,096 blocks and 65,536 decoded triples cut decoding work by 48.3%. It still fetched and copied the same 583,996,620 payload bytes. In four alternating public replays its mean time rose from 68.79 to 86.32 s. All 240,000 ordered vectors across the four timed and two instrumented passes matched. A narrower follow-up is to consume unboxed triples directly from the cursor payload, measuring copies, managed allocation, time and ranked results on the same stream. [Full first-stream control, keyed cache bounds and raw evidence](posting-report.md)

In both pinned REPLs load `probe.cljc`, then call `(search-cost-probe/run-probe! database query-file output)` on the documented subset indexes. Run `jolt run compare.clj NATIVE_OUTPUT JVM_OUTPUT` from this directory. Keep JVM client direct linking disabled for diagnostic var interception. [Probe](probe.cljc) · [Row checker](compare.clj) · [Original subset preparation](../../search/README.md)
