# Original write workload on Jolt

Jolt `d966baa1402c6237310b08a54701abe07d103a3a` supports synchronous three-argument Datalog transactions, transaction metadata, dereferenceable async writes and completion callbacks. The control compared 128 independently submitted callbacks and all 130 durable entity values after close/reopen with JVM Datalevin `fc56446e29e0384e4ce5e373c29b6c524c263255`. The original JVM may merge concurrent submissions, so several callbacks can receive a shared report. Jolt serializes queue writes and supplies their individual reports. A separate native test exercises failure delivery, scoped-read close rejection, pending writes during close, an independent open handle and a callback that closes its own connection. [Cross-engine control](async.clj) · [Native lifetime test](lifetime.jolt)

## Full pure-write control

The original seed-42 Datalog strict-WAL benchmark wrote one million people in 1,000 requests and verified all four indexed attribute counts. Fresh handles then looked up 48 primary-key slots across and outside the loaded range. Every projected field and every miss matched. The machines ran concurrent correctness workloads during capture. [Measured revisions, timing and peak RSS](million-batch1000.json) · [Native sample](jolt-bd49ca67-million.edn) · [JVM sample](jvm-fc56446e-million.edn)

The two- and four-caller versions also passed at one million people on Jolt `bd49ca67be48f02ead76cfd67bdf131074da5148` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. Jolt's measured write phases took 179.70 s and 267.98 s respectively. The JVM took 12.68 s and 8.05 s. Both engines completed all 1,000 submitted requests in each case. The original attribute counts and all 48 reopened value samples matched under both caller counts. These captures shared the host with other workloads. [Raw measurements, peak memory and reopened values](concurrent-bd49ca67.tar.gz)

Run `run.py --help` for the original pure and mixed driver. Set `--engine jvm`, `--engine jolt` and `--engine compare` in order against the same output root. This control used `--task dl-sync-wal --batch 1000 --threads 1 --records 1000000 --profile strict`. A mixed run can take `--mixed 1000000` and existing pure-target directories in `--jvm-image` and `--jolt-image`, which it clones separately before mutating them.

## Published Write configurations

The upstream tables contain 84 distinct Datalevin configurations. The matrix includes 24 single-caller Datalog writes, 24 single-caller KV writes, 16 concurrent Datalog writes, 12 KV cache-policy writes and eight mixed read/write workloads. The earlier 62 small-input configurations covered a different selection. [Published workloads](../../../../benchmarks/write-bench/README.md)

All 19 published pure-write configurations at batch size 1,000 passed on Jolt `bd49ca67be48f02ead76cfd67bdf131074da5148` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. Each case wrote one million records, completed its 1,000 requests and matched all 48 reopened sample slots. Across those 19 cases the measured phases summed to 5,600.69 seconds on Jolt and 336.16 seconds on the JVM. Other correctness runs shared the host. [Per-case elapsed time, peak RSS, original reports and reopen samples](pure-b1000-bd49ca67-fc56446e.tar.gz)

At batch size one, the same revisions completed all three explicit LMDB flag settings in the upstream synchronous KV comparison. Each engine submitted one million individual puts per setting, verified the record count and reopened the store. All 48 sampled slots and the effective flags matched in each pair. These timings are from single passes on the shared host. Peak RSS includes verification. [Six original reports, reopened values and process measurements](kv-policies-b1-bd49ca67-fc56446e.tar.gz)

| KV setting | Jolt `bd49ca67` seconds | JVM `fc56446e` seconds | Jolt peak MiB | JVM peak MiB |
|---|---:|---:|---:|---:|
| `nometasync` | 475.90 | 389.91 | 277 | 658 |
| `nosync` | 52.60 | 29.34 | 294 | 800 |
| `writemap` + `mapasync` | 31.87 | 6.25 | 301 | 1,091 |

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

## Full mixed KV strict-WAL runs

The original seed-42 mixed KV schedule was also run at both published strict-WAL sync modes, from independent clones of each engine's closed pure batch-1,000 seed. Each run performed one million `get-value` reads paired with one million single-put `transact-kv` calls (`:string` keys, `:data` values), one caller, and verified the final store after reopen; all 48 reopened samples matched across engines. Both the synchronous and asynchronous callbacks reported all 1,000,000 successful writes and 1,000,000 requests.

| Mode | Engine and revision | Measured seconds | Requests/s | Completion mean / p95 | Whole process / peak RSS |
| --- | --- | ---: | ---: | ---: | ---: |
| sync | JVM `fc56446e` | 237.96 | 4,202.37 | 0.232 / 0.552 ms | 265.17 s / 620,494,848 B |
| sync | Jolt `bd49ca67` | 414.44 | 2,412.91 | 0.364 / 0.684 ms | 443.48 s / 428,195,840 B |
| async | JVM `fc56446e` | 13.97 | 71,563.77 | 11.932 / 16.699 ms | 26.81 s / 1,436,729,344 B |
| async | Jolt `bd49ca67` | 638.61 | 1,565.89 | 547.993 / 1,009.104 ms | 665.76 s / 479,182,848 B |

The asynchronous call latency measures enqueue time, while completion latency includes the eventual callback. The Jolt result therefore shows a large queue/drain cost under this one-caller million-request schedule even though its enqueue calls return quickly; it should not be read as a synchronous per-request latency. The benchmark records the native strict WAL profile and logical environment flags (`:nordahead`, `:nosync`, `:notls`); `:nosync` is an LMDB environment flag, while the Datalevin WAL strict profile explicitly flushes each journal record. The code calls the native flush API, but these runs did not trace kernel `fsync` syscalls. Both engines share the host and the cases were captured sequentially, so process-wide RSS includes runtime and verification work outside the measured phase. [Sync pair receipts](mixed-kv-sync-wal-strict-b1000-t1.tar.gz) · [Async pair receipts](mixed-kv-async-wal-strict-b1000-t1.tar.gz). These archives retain both reports, public state audit, 48-value reopen comparison, process logs, source revisions and exact workload metadata; the live output directory used for the capture was `/private/tmp/dtlv-write-84-bd49ca67`.
