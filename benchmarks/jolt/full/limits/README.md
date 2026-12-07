# IMDb JOB under 2 GiB and 4 GiB

All 113 original IMDb JOB queries returned the same answers on the frozen Jolt baseline, the mixed-width Jolt candidate and upstream JVM Datalevin. Every one of the 2,034 primary observations matched the frozen oracle, including the five empty relations in each pass. [All 113 query comparisons](all-queries.md) · [Per-query values and individual timings](per-query.csv)

## Results

Times below sum the 113 public queries in seconds. Peak memory is the kernel cgroup high-water mark. Guest reads cover all three passes and startup.

| Limit | Engine | First pass | Retained 1 | Retained 2 | Retained mean | Peak GiB | Guest reads GiB | Evidence |
|---|---|---:|---:|---:|---:|---:|---:|---|
| 2 GiB | Baseline Jolt | 17.717 | 15.640 | 16.267 | **15.953** | 2.00 | 28.99 | [Rows](runs/baseline-2/rows.ednl) · [Counters](runs/baseline-2/metrics.json) |
| 2 GiB | Optimized Jolt | 13.569 | 9.640 | 9.674 | **9.657** | 2.00 | 9.37 | [Rows](runs/candidate-2/rows.ednl) · [Counters](runs/candidate-2/metrics.json) |
| 2 GiB | Upstream JVM | 546.352 | 625.982 | 687.620 | **656.801** | 2.00 | 543.65 | [Rows](runs/jvm-2/rows.ednl) · [Counters](runs/jvm-2/metrics.json) |
| 4 GiB | Baseline Jolt | 14.767 | 9.884 | 9.551 | **9.718** | 4.00 | 3.70 | [Rows](runs/baseline-4/rows.ednl) · [Counters](runs/baseline-4/metrics.json) |
| 4 GiB | Optimized Jolt | 11.729 | 7.578 | 7.559 | **7.569** | 3.07 | 2.63 | [Rows](runs/candidate-4/rows.ednl) · [Counters](runs/candidate-4/metrics.json) |
| 4 GiB | Upstream JVM | 304.494 | 369.923 | 405.055 | **387.489** | 4.00 | 267.32 | [Rows](runs/jvm-4/rows.ednl) · [Counters](runs/jvm-4/metrics.json) |

At 2 GiB, the candidate cut retained time by **39.5%** against baseline Jolt and was faster on 91 queries. At 4 GiB it cut time by **22.1%** and was faster on 80. The candidate at 2 GiB (9.657 s) was within 0.061 s of baseline Jolt at 4 GiB (9.718 s). Query 30a delivered the largest gain at 2 GiB, from 680.50 to 38.69 ms. At 4 GiB the largest gain was 20c, from 310.98 to 27.19 ms. The largest regressions were 17d at 2 GiB (214.62 to 236.95 ms) and 31a at 4 GiB (148.96 to 177.55 ms).

The JVM took **68.0×** the candidate’s retained suite time at 2 GiB and **51.2×** at 4 GiB. It was faster on 8c and 17e at both limits, and on 8b at 4 GiB. The original JVM data file was 16,157,523,968 bytes. At 2 GiB the guest device supplied 543.65 GiB of reads to the JVM, 28.99 GiB to baseline Jolt and 9.37 GiB to the candidate across three passes. The measurements include each implementation’s storage layout and access pattern. This was an immutable read workload on Jolt and the original DLMDB-backed read workload on the JVM.

All six primary cells finished with zero swap use and zero kernel OOM events. The JVM retained totals varied by seed and pass, reaching 625.982 and 687.620 s at 2 GiB and 369.923 and 405.055 s at 4 GiB. The table preserves both observations.

## What ran

The workload is the original ordered set of 113 public `datalevin.core/q` calls on 277,878,454 IMDb facts. The frozen Jolt baseline uses engine revision `fdf50d78` and the V1 snapshot (4,796,402,795 bytes). The baseline capture harness is available at `f7c19cbf`. The candidate at `84982b35` uses the mixed-width V2 snapshot (3,528,468,521 bytes), exact reference postings, deferred string filtering, sparse join domains and row buffers that spill above 32 MiB per group. The original JVM implementation is `fc56446e`. [Implementation and snapshot manifest](../results/2026-12-06/mixed-width/README.md) · [Original JVM query definitions](https://github.com/datalevin/datalevin/blob/fc56446e29e0384e4ce5e373c29b6c524c263255/benchmarks/JOB-bench/src/datalevin_bench/core.clj)

All three engines ran as native ARM64 processes in a six-vCPU Debian 13 guest on an Apple M4 Pro. The guest used kernel `6.12.118+deb13-arm64`, 4 KiB pages, a local ext4 virtual disk and no swap. The two Jolt libraries were compiled with GCC 14.2 and the project's C++17 release build command. Both used the same native Jolt v0.8.33 binary, built from tag `v0.8.33` and its patched Chez Scheme 10.4.1 runtime. The JVM used GraalVM CE 25.0.2 and Clojure 1.12.6. Both upstream database copies started with the same SHA-256, `b39b8b6af4d317306bee7628a96751b10d97787d0888e636be7ee3ac87f00089`. All 164 files in the candidate snapshot passed the published manifest check. [Source revisions and SHA-256 hashes](provenance.json)

Each measurement used a fresh Linux cgroup. The runner set `memory.max` to 2,147,483,648 or 4,294,967,296 bytes and `memory.swap.max` to zero, and verified the child process's group before timing. The budget covers the process tree, its private allocations, kernel charges and charged file-cache pages. The databases were copied from the staging mount onto the guest block device before measurement. The runner synced and dropped the guest file cache before each cell. The host retained its normal file cache. Disk reads here refer to the guest virtual block device.

The engines ran serially. Each REPL kept one open database through the first pass and two retained passes. The query timer includes planning, execution and result realization. The independent oracle check and writing each observation run outside the timer. The reported retained mean is the arithmetic mean of the two complete retained passes. The JVM disabled query-result caching and cleared the plan cache before each query, with reservoir seeds 397, 397 and 396 in pass order. The separately recorded process wall clock includes startup, opening, all three passes and validation. [Jolt capture](../compare/jolt-replay.clj) · [JVM capture](../compare/jvm-capture.clj)

### JVM heap control

An exploratory 4 GiB run with a 1,024 MiB Java heap stopped on query `25a` after returning 57 correct answers. The REPL reported `Java heap space`, and Linux recorded zero OOM kills. The same query succeeded for both reservoir seeds in a live 2 GiB cgroup with a 1,408 MiB heap. The primary runs set the maximum Java heap to 68.75% of each cgroup limit (1,408 MiB and 2,816 MiB) and start at 64 MiB. Each primary JVM series starts with its own copy of the pinned database because opening the upstream store can write metadata. [Initial 4 GiB REPL log](runs/pilots/jvm-4-initial-1024m/repl.log) · [2 GiB retry](runs/pilots/heap-2-1408/repl.log)

### Spill verification

Debian's default `/tmp` used tmpfs during the primary runs. We repeated all three optimized Jolt passes at each limit with `DATALEVIN_JOLT_SPILL_DIR` on a dedicated ext4 directory. All 678 observations matched the oracle. The retained means were 9.688 s at 2 GiB and 7.572 s at 4 GiB. The directories stayed empty and their modification times stayed unchanged across each run, so JOB never created a spill file at the default 32 MiB per-group threshold. [2 GiB scratch check](runs/validation/candidate-disk-2/scratch.json) · [4 GiB scratch check](runs/validation/candidate-disk-4/scratch.json)

With the threshold lowered to one byte, the Linux REPL regression fixture exercised disk spill, scratch-directory failure and recovery on the same open handle. A separate upstream JVM REPL verified the identities and order of all 113 original query forms. [Linux spill fixture](runs/validation/linux-spill-fixtures.log) · [JVM query provenance](runs/validation/jvm-provenance.log)

## Replay

Use a dedicated Linux guest with cgroup v2 memory and I/O controllers enabled. Place the snapshot and a fresh copy of the upstream JVM database on guest-local storage. The original capture instructions cover building the two native libraries, generating the original query forms and collecting the pinned upstream Java classpath. [Full-data setup](../README.md) · [Original JVM setup](../compare/jvm-README.md)

For native ARM64 Linux, this run used the release sources with their pinned submodules and compiler seed. Run the following from the Jolt v0.8.33 checkout with a C/C++ toolchain, its build dependencies, and an absolute output directory in `BUILD`.

```sh
sh host/chez/provision-chez.sh "$BUILD/chez" 10.4.1 cc
export PATH="$BUILD/chez/bin:$PATH" JOLT_CHEZ="$BUILD/chez/bin/scheme"
export JOLT_CHEZ_CSV="$BUILD/chez/lib/csv10.4.1/tarm64le" JOLT_VERSION=v0.8.33
mkdir -p target/release
scheme --script host/chez/build-jolt.ss release target/release/jolt
target/release/jolt --version
```

Prepare a file of forms for each REPL. For Jolt, start in the relevant checkout's `benchmarks/jolt` directory and use absolute dataset and output paths. Set `DATALEVIN_DLMDB_LIBRARY` and `DATALEVIN_JOLT_COLUMNS_LIBRARY` to the matching Linux libraries. The final path below is inside the new directory that the measurement runner creates.

```clojure
(load-file "full/compare/jolt-replay.clj")
(jolt-replay/capture! "/data/snapshot" "/data/replayed-queries.edn"
                      "/data/full-oracle.edn" "/data/runs/candidate-2/rows.ednl")
:repl/quit
```

```sh
sudo --preserve-env=HOME,DATALEVIN_DLMDB_LIBRARY,DATALEVIN_JOLT_COLUMNS_LIBRARY \
  python3 "$LIMITS/measure.py" --drop-guest-caches --gib 2 \
  --directory /data/runs/candidate-2 --stdin /data/candidate-2.forms -- "$JOLT" repl
```

For the JVM, set `JVM_CAPTURE_DB`, `JVM_CAPTURE_TEST` and `JVM_CAPTURE_OUTPUT` as in the upstream capture. Send a `(load-file "/absolute/path/to/jvm-capture.clj")` form to `clojure.main`. Use the saved JVM options and resolved classpath from the pinned checkout. Check the REPL completion marker and all 339 observations. A Java exception can return control to the REPL with a zero process exit status.

```sh
sudo --preserve-env=HOME,JVM_CAPTURE_DB,JVM_CAPTURE_TEST,JVM_CAPTURE_OUTPUT \
  python3 "$LIMITS/measure.py" --drop-guest-caches --gib 2 \
  --directory /data/runs/jvm-2 --stdin /data/jvm.forms -- \
  "$JAVA" -Xms64m -Xmx1408m "@$JVM_OPTIONS" -cp "$JOB_CLASSPATH" clojure.main
```

Use distinct `baseline-2`, `candidate-2`, `jvm-2`, `baseline-4`, `candidate-4` and `jvm-4` output directories. The comparison reuses the original structural EDN verifier to check every individual result and timing before combining the two Jolt series with the common JVM control at each limit.

```sh
python3 "$LIMITS/compare.py" --jolt "$JOLT" --runs /data/runs --output /data/per-query.csv
```
