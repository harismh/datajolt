# Remote four-worker IDoc snapshots

The six four-worker remote configurations took **163.94 s** on Jolt `885f1481`, down from **360.62 s** on `ec6262e8` (**2.20× faster**). The saved JVM `fc56446e` took **123.08 s**. Jolt won 1 of those six cells. Across both worker counts the 12 remote cells totaled 327.01 s on Jolt and 658.07 s on the JVM. The 12 embedded cells totaled 148.07 and 59.95 s respectively. [All configurations and individual memory peaks](per-configuration.csv)

| Deployment | Workers | Jolt `ec6262e8` | Jolt `885f1481` | JVM `fc56446e` | Jolt wins against JVM |
|---|---:|---:|---:|---:|---:|
| Embedded | 1 | 71.59 s | **77.27 s** | 38.47 s | 0/6 |
| Embedded | 4 | 71.52 s | **70.80 s** | 21.47 s | 0/6 |
| Remote | 1 | 154.59 s | **163.07 s** | 534.99 s | 6/6 |
| Remote | 4 | 360.62 s | **163.94 s** | 123.08 s | 1/6 |

In the complete matrix, four-worker strict A took 25.13 s on Jolt versus 26.51 s on the JVM. Strict read-only C took 21.04 versus 15.21 s. Relaxed four-worker F, the read-modify-write workload, took 89.78 s in a fresh Jolt `61940806` control and 32.59 s at `885f1481`. [Matched runs](captures.tar.gz)

A reader can obtain a snapshot token, then issue a query after a peer has committed. A bounded journal tracks document IDs changed within the last 32 ordinary commits. For eligible older snapshots, postings prove matches for unchanged IDs. The executor checks affected documents against the requested snapshot. It falls back to the complete saved snapshot when history, schema or snapshot coverage is insufficient. [Snapshot handling](../../../../../../src/datalevin/core.jolt) · [Revision coverage](../../../../../../src/datalevin/jolt/idoc_index.jolt)

In the isolated strict four-worker A measurement, Jolt `40972f3c` verified 12,670,000 documents in 2,308 IDoc requests. Jolt `dea05c1e` verified 1,742. Summed server IDoc time fell from 59.12 to 7.61 s and total workload time from 76.61 to 25.57 s. Four-worker C, which had zero stale documents to recheck, took 22.25 and 22.16 s. The median of ten non-IDoc write batches moved from 129.22 to 131.34 ms with overlapping ranges. [Trace counters by commit](paired-traces.json) · [Timing and row checks](summary.json)

Each configuration loaded 10,000 seeded documents and performed 1,000 warmup operations before the 10,000 timed operations. Each cell also ran a separate warmup process and measurement process on freshly seeded stores. Every original pass-pair check accepted the configuration, operation schedule, dataset and correctness vectors against JVM `fc56446e`. A separate operation-level replay compared all 22,000 operations across A and C, 20,000 reopened documents and 40 reopened query results. Independent remote checks covered two document attributes, projected old values, concurrent readers and writers, rollback, revision gaps and reopen. [REPL captures and original checks](captures.tar.gz) · [Separate-process regression](../../../remote/idoc-journal.clj)

Time is the sum of the original measurement clocks, one retained run per configuration on a shared Apple M4 Pro. Memory is the highest simultaneous sum of sampled Jolt runtime processes during each role, including setup and verification. The sampler recorded RSS and macOS physical footprint at approximately 200 ms intervals. The archived JVM remote used four active processors and a 2 GiB heap. Jolt saw the host’s 14 logical CPUs. Comparable JVM memory samples were unavailable for these cells. [Per-cell measurements](per-configuration.csv) · [Earlier matrix](../2026-12-07-postings/README.md)
