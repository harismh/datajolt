# Strict asynchronous Write grouping

Jolt Datalevin `bd49ca67be48f02ead76cfd67bdf131074da5148` and original JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255` ran the same inputs. The original seed-42 mixed Write path issued 2,048 public
single-row async upserts after 512 initial records per store, with
an indexed read before every write. The original generator, person
schema, store flags, strict durability profile, callback contract and
one-caller harness were preserved. The two arms differed only in the
outstanding-request limit, one versus the original 1,000. Fresh stores
were used for every arm. The pinned native and JVM processes ran
sequentially on the shared host.

Each arm completed 2,048 exactly-once successful callbacks and reached
equal committed, applied and durable LSNs. After close and reopen,
every key and field matched the deterministic expected final data in
all 24 cases, with 954 final records in each store. The canonical
expected values matched across engines.
[Revisions, data digest and process resources](group-provenance.edn)

## Uninstrumented request-to-callback timing

| API | Engine | One outstanding, seconds | Original limited queue, seconds |
| --- | --- | ---: | ---: |
| KV | Jolt | 0.962 / 1.298 | 0.851 / 0.782 |
| KV | JVM | 1.124 / 5.016 | 0.031 / 0.020 |
| Datalog | Jolt | 8.189 / 7.102 | 4.107 / 3.368 |
| Datalog | JVM | 1.936 / 1.400 | 0.305 / 0.125 |

Each row has ABBA samples. The timing includes generating the request,
its indexed read and write submission, and waiting for all callbacks.
It excludes initial seeding, final verification, close and reopen.
Both engines had whole-process runtime warming and shared-host variance.
The bounded native KV samples averaged 31.7 times the bounded JVM KV
samples. The earlier million-request run's ratio was about 45.7.
This small control isolates commit grouping without repeating the
million-person working set.

## Actual commit and durability boundaries

| API | Engine and policy | Native commits | WAL records | Explicit segment forces |
| --- | --- | ---: | ---: | ---: |
| KV | Jolt, one or bounded | 2,048 | 2,048 | 2,048 |
| KV | JVM, one | 2,048 | 2,048 | 0 |
| KV | JVM, bounded | 7 | 7 | 0 |
| Datalog | Jolt, one or bounded | 2,048 | 2,048 | 2,048 |
| Datalog | JVM, one | 2,048 | 2,048 | 0 |
| Datalog | JVM, bounded | 5 | 5 | 0 |

Native records one strict append and one successful explicit WAL
force per commit. The trace hooks observe the native call boundaries.
The original JVM operated in DSYNC sync-on-write mode, then completed
WAL policy for each group. Its phase observer counted the same number
of WAL completions, native commits and joint publications in all
four traced arms. These are application and native-call boundaries.
There was no separate kernel syscall trace.

With the original bounded policy, the JVM async queue coalesced
the KV writes into groups of 45, 214, 166, 371, 557, 602 and 93 requests.
Datalog coalesced into groups of 2, 221, 821, 216 and 788. The 2,048
logical callbacks remained individual notifications. The JVM Datalog
callbacks received group-sized report payloads in the bounded test.
Jolt's reports retained per-request sizes. Native peaks at the traced
submission boundary were 80 KV and 43 Datalog requests in flight,
while both bounded JVM traces reached the original cap of 1,000.
All one-outstanding traces peaked at one. The hook-free JVM KV
bounded samples produced eight and fourteen committed LSNs.
The group sizes vary with the schedule.

[Native per-arm receipts](group-native.ednl) · [JVM per-arm receipts](group-jvm.ednl)

## Replay

Run `group-replay.py` with the native worktree, fresh output directory,
pinned original JVM checkout, Jolt executable, DLMDB library, cached
JVM classpath file, and 2,048 requests. It runs the original mixed
context and the original harness on the exact frozen runtimes. Run
`group-check.clj` with the generated native and JVM results files
to check the commit and callback accounting.
