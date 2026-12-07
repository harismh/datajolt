# IDoc posting scans on Jolt

All 24 original IDoc configurations completed on Jolt `ec6262e8`. The embedded runs took **143.12 s** in total versus **59.95 s** on JVM `fc56446e`. The separate client/server runs took **515.21 s** versus **658.07 s**. Jolt finished faster in **0/12 embedded** and **6/12 remote** configurations. Each sum covers 120,000 measured operations. [All configuration timings](per-configuration.csv) · [Checks and totals](summary.json)

| WAL | Workers | Workload | Embedded Jolt (s) | Embedded JVM (s) | Remote Jolt (s) | Remote JVM (s) |
|---|---:|---|---:|---:|---:|---:|
| strict | 1 | A | 12.23 | 6.21 | 24.53 | 167.56 |
| strict | 1 | C | 9.57 | 3.22 | 22.11 | 68.04 |
| strict | 1 | F | 15.16 | 6.79 | 31.47 | 98.29 |
| strict | 4 | A | 11.94 | 2.45 | 71.29 | 26.51 |
| strict | 4 | C | 9.13 | 1.04 | 21.66 | 15.21 |
| strict | 4 | F | 14.99 | 6.83 | 87.00 | 32.05 |
| relaxed | 1 | A | 10.99 | 5.95 | 23.59 | 79.07 |
| relaxed | 1 | C | 9.25 | 5.24 | 21.07 | 60.21 |
| relaxed | 1 | F | 14.39 | 11.06 | 31.83 | 61.82 |
| relaxed | 4 | A | 11.51 | 3.73 | 79.26 | 11.52 |
| relaxed | 4 | C | 9.15 | 1.24 | 21.13 | 7.07 |
| relaxed | 4 | F | 14.80 | 6.18 | 80.28 | 30.72 |

The six single-worker server configurations took **154.59 s on Jolt** and **534.99 s on the JVM** in total. The six four-worker configurations took **360.62 s on Jolt** and **123.08 s on the JVM**. Jolt won 6/6 with one worker and 0/6 with four. The earlier saved Jolt builds `c5bd90aa` (embedded) and `336d40d1` (server) took 388.31 s and 2,168.53 s across their respective 12 cells. Those earlier builds include other engine and server differences. [Historical measurements](../../README.md#saved-full-workload-timings)

The original seed-42 workload starts with 10,000 documents and performs 1,000 warmup operations before the retained 10,000-operation measurement. A mixes reads and updates, C is read-only, and F mixes reads and read-modify-writes. All include IDoc queries. Database setup and warmup are excluded from the reported elapsed time. Remote measurements include the local client and server round trip. The JVM times come from the saved original measurement reports. The checker compared each schedule, configuration, correctness result and sample count. Both series were measured on the shared M4 Pro at different times. A single retained timing per source and cell gives an indicative comparison. [Original workload and saved JVM captures](../../README.md) · [REPL and server transcripts](captures.tar.gz)

## Change measured between Jolt revisions

The matched Jolt runs below isolate the IDoc code from `3ac7d9c7` to `10532ade`. Each row uses the same workload and durability on both revisions. The full matrix above ran on the integrated port. [Per-cell results and source SHAs](summary.json)

| Deployment and workload | Jolt `3ac7d9c7` | Jolt `10532ade` | Speedup |
|---|---:|---:|---:|
| embedded strict-4-A | 22.884 s | 12.243 s | 1.87× |
| embedded strict-4-C | 23.469 s | 9.028 s | 2.60× |
| embedded strict-1-C | 24.174 s | 9.493 s | 2.55× |
| embedded relaxed-4-F | 25.217 s | 15.300 s | 1.65× |
| remote strict-1-C | 38.023 s | 21.797 s | 1.74× |

After the subsequent graph-planner merge at `61940806`, three original configurations were independently repeated. Embedded strict/4 C took 10.568 s, embedded strict/4 A took 12.928 s, and remote strict/1 C took 22.003 s. The original schedule and correctness checks passed in each. A separate live REPL combined ranked graph joins with IDoc predicates, updated a document and checked the old snapshot and reopened database. [Integration transcripts](captures.tar.gz)

A literal scan reuses predicate results for identical leaf sets within the scan. The cache holds at most 256 entries of at most 1,024 characters each. A range scan on a qualified path verifies the exact numeric type and value, and checks other leaves on a key collision. Standalone IDoc projections avoid constructing per-row binding maps when the output bindings allow it. This works with the existing posting format. [Index matcher](../../../../../../src/datalevin/jolt/idoc_index.jolt) · [Projection](../../../../../../src/datalevin/jolt/query.cljc)

On a store written by the previous revision, all five probe shapes visited the same postings and returned the same full sets of IDs. Full posting decodes fell from 1,213 to zero for the qualified numeric range and from 488 to 27 for the recursive wildcard. Two additional original seeded A and C traces matched 22,000 scheduled operation results, including 5,171 exact query ID sets. Reopening the stores verified all 20,000 final documents and 40 queries. Under concurrent writes the existing snapshot scan can still dominate mixed workloads. [Exact-trace and decode receipts](captures.tar.gz)
