# Original write workload on Jolt

Jolt `d966baa1402c6237310b08a54701abe07d103a3a` supports synchronous three-argument Datalog transactions, transaction metadata, dereferenceable async writes and completion callbacks. The control compared 128 independently submitted callbacks and all 130 durable entity values after close/reopen with JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255`. The original JVM may merge concurrent submissions, so several callbacks can receive a shared report. Jolt serializes queue writes and supplies their individual reports. A separate native test exercises failure delivery, scoped-read close rejection, pending writes during close, an independent open handle and a callback that closes its own connection. [Cross-engine control](async.clj) · [Native lifetime test](lifetime.jolt)

## Full pure-write control

The original seed-42 Datalog strict-WAL benchmark wrote one million people in 1,000 requests and verified all four indexed attribute counts. Fresh handles then looked up 48 primary-key slots across and outside the loaded range. Every projected field and every miss matched. The machines ran concurrent correctness workloads during capture. [Measured revisions, timing and peak RSS](million-batch1000.json) · [Native sample](jolt-bd49ca67-million.edn) · [JVM sample](jvm-fc56446e-million.edn)

The two- and four-caller versions also passed at one million people on Jolt `bd49ca67be48f02ead76cfd67bdf131074da5148` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. Jolt's measured write phases took 179.70 s and 267.98 s respectively. The JVM took 12.68 s and 8.05 s. Both engines completed all 1,000 submitted requests in each case. The original attribute counts and all 48 reopened value samples matched under both caller counts. These captures shared the host with other workloads. [Raw measurements, peak memory and reopened values](concurrent-bd49ca67.tar.gz)

Run `run.py --help` for the original pure and mixed driver. Set `--engine jvm`, `--engine jolt` and `--engine compare` in order against the same output root. This control used `--task dl-sync-wal --batch 1000 --threads 1 --records 1000000 --profile strict`. A mixed run can take `--mixed 1000000` and existing pure-target directories in `--jvm-image` and `--jolt-image`, which it clones separately before mutating them.

## Published Write configurations

The upstream tables contain 84 distinct Datalevin configurations. The matrix includes 24 single-caller Datalog writes, 24 single-caller KV writes, 16 concurrent Datalog writes, 12 KV cache-policy writes and eight mixed read/write workloads. The earlier 62 small-input configurations covered a different selection. [Published workloads](../../../../benchmarks/write-bench/README.md)

`matrix.py` runs the JVM and native REPLs against fresh databases for each configuration. The original driver verifies full record counts, completed requests and callbacks. The replay reopens the databases, checks projected fields against the original generator, compares the sampled fields between engines after mixed writes, and compares the effective KV flags. Mixed workloads use independent copies of each engine's closed batch-1,000 seed. Completed cases retain the raw benchmark reports and process time and memory measurements. Rerun the same command to resume.

```sh
python3 examples/jolt/parity/write/matrix.py \
  --jolt /path/to/jolt --jolt-revision bd49ca67be48f02ead76cfd67bdf131074da5148 \
  --jvm-root /path/to/datalevin-fc56446e29e0384e4ce5e373c29b6c524c263255 \
  --jvm-cp /path/to/jvm.cp --output /path/to/write-reports
```

The default is one million people per database and one million read/write pairs per mixed workload. Use `--list` to see the case names. A selected mixed case needs its matching pure batch-1,000 case in the same output directory.

## Full mixed Datalog run

With one million original people already stored, Jolt `bd49ca67be48f02ead76cfd67bdf131074da5148` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` each issued one million random reads paired with one million strict-WAL Datalog writes using the original seed-42 synchronous one-caller driver. Both completed the original four-attribute cardinality verifier, and 48 sampled primary keys and field sets matched after fresh reopen. Native measurement took 5,115.24 s (195.49 requests/s), JVM 300.82 s. Their complete correctness processes took 5,941.30 s / 4,794,859,520 B peak RSS and 319.24 s / 2,151,268,352 B respectively on the shared host. The independent input clones, full phase receipts and audit used the same driver as the pure write. [Original phase reports and reopened samples](mixed-million-bd49ca67.tar.gz)
