# Original write workload on Jolt

Jolt `d966baa1402c6237310b08a54701abe07d103a3a` supports synchronous three-argument Datalog transactions, transaction metadata, dereferenceable async writes and completion callbacks. The control compared 128 independently submitted callbacks and all 130 durable entity values after close/reopen with JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255`. The original JVM may merge concurrent submissions, so several callbacks can receive a shared report. Jolt serializes queue writes and supplies their individual reports. A separate native test exercises failure delivery, scoped-read close rejection, pending writes during close, an independent open handle and a callback that closes its own connection. [Cross-engine control](async.clj) · [Native lifetime test](lifetime.jolt)

## Full pure-write control

The original seed-42 Datalog strict-WAL benchmark wrote one million people in 1,000 requests and verified all four indexed attribute counts. Fresh handles then looked up 48 primary-key slots across and outside the loaded range. Every projected field and every miss matched. The machines ran concurrent correctness workloads during capture. [Measured revisions, timing and peak RSS](million-batch1000.json) · [Native sample](jolt-bd49ca67-million.edn) · [JVM sample](jvm-fc56446e-million.edn)

Run `run.py --help` for the original pure and mixed driver. Set `--engine jvm`, `--engine jolt` and `--engine compare` in order against the same output root. This control used `--task dl-sync-wal --batch 1000 --threads 1 --records 1000000 --profile strict`. A mixed run can take `--mixed 1000000` and existing pure-target directories in `--jvm-image` and `--jolt-image`, which it clones separately before mutating them.
