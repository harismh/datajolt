# STATS-CEB on the full dataset

Jolt `26048467677f` and JVM Datalevin `fc56446e29e0` matched every published count on all 146 original bindings. Three passes per engine produced **876 verified observations**. Jolt took **2.580 s** per retained suite and peaked at **378.3 MiB RSS**. The JVM took **5.605 s** and peaked at **2,505.9 MiB RSS**. [All 146 bindings](results/per-binding.md) · [Timing and memory CSV](results/per-binding.csv) · [Full commit SHAs and binary digests](results/provenance.json)

## Queries

| Runtime and Datalevin commit | First pass | Retained 1 | Retained 2 | Retained mean | Peak process RSS | Three-pass process wall time |
|---|---:|---:|---:|---:|---:|---:|
| Jolt `26048467677f` | 2.580 s | 2.571 s | 2.589 s | **2.580 s** | **378.3 MiB** | 8.779 s |
| JVM `fc56446e29e0` | 7.799 s | 5.663 s | 5.547 s | **5.605 s** | **2,505.9 MiB** | 25.493 s |

Jolt used **84.9% less peak resident memory** and ran the retained suite **2.17× as fast** on this workload. Jolt was faster on 120 bindings and the JVM on 26. Binding 143 accounted for the largest absolute time difference, 35.44 ms on Jolt versus 585.70 ms on the JVM. Binding 73 favored the JVM, 15.32 ms versus 29.52 ms on Jolt. The largest count, 17,849,233,970 for binding 58, took 17.86 ms on Jolt and 29.20 ms on the JVM. These are means of the two retained observations for each binding. [Jolt raw timings and RSS](results/runs/jolt-26048467677f-query/counts.csv) · [JVM raw timings and RSS](results/runs/jvm-fc56446e29e0-query/counts.csv)

## Bulk loading

| Runtime and Datalevin commit | Import process wall time | Sampled peak process-tree RSS | Store after close |
|---|---:|---:|---:|
| Jolt `26048467677f` | 2.767 s | 268.0 MiB | 185.3 MiB |
| JVM `fc56446e29e0` | 9.921 s | 1,068.0 MiB | 314.0 MiB |

Both loaders started with the same eight TSVs and fresh output directories. The input contained **1,029,842 rows and 4,945,922 non-null datoms across 43 attributes**. Jolt streamed the numeric and reference data into an immutable column snapshot. The JVM ran the upstream verifier’s `load-tables!` and `fill-db` against DLMDB. The timings include process startup, input conversion performed by the loader, validation and close. Preparing the common TSVs happened once before timing. All 43 persisted column counts were checked against the TSVs using the Jolt catalog and a separate reopened JVM process. [Source table sizes and digests](results/inputs.json) · [Jolt catalog](results/jolt-26048467677f-catalog.tsv) · [JVM store check](results/jvm-stored-facts.log)

The process-tree RSS sum was sampled every 100 ms plus collection time. This includes the Python driver and native converter when both are resident and can miss a short peak. The kernel also recorded individual maximum RSS values of 247.6 MiB for the Jolt import command and 1,081.9 MiB for the JVM import command. Store size is the sum of regular file lengths after close. [Jolt import counters](results/runs/jolt-26048467677f-load/metrics.json) · [JVM import counters](results/runs/jvm-fc56446e29e0-load/metrics.json)

## What was measured

The Datalevin revisions are Jolt `26048467677f1a92821d3dff8c06b78f57db9d57` and JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. The Jolt v0.8.33 executable used a fresh build of the commit's native library with Apple clang 21, C++17 and `-O3`. The JVM ran GraalVM CE 25.0.2 and Clojure 1.12.6. All four measurements ran serially on a 14-core Apple M4 Pro with 24 GiB of RAM and macOS 27.0.1. There was no added process, VM or heap limit. The JVM selected its ordinary 6 GiB maximum Java heap. Host file caches were left as found. [Runtime and source provenance](results/provenance.json)

The original Datalevin translator produced 146 forms spanning 58 distinct join shapes from the published SQL. Each engine reopened its own store once and executed those forms in the original order. The timer starts immediately before the count call and stops when its integer result returns. Reading benchmark inputs, validating the count and sampling RSS happen outside that interval. The JVM uses the verifier’s `execute/count-plan*` with result caching disabled, parser and plan caches cleared before each call, and reservoir seed 396. Jolt’s `datalevin.core/count-query` parses the same form and combines per-key multiplicities along a join tree. The supported path counts numeric and reference joins over immutable columns, with the counts for distinct join keys held in memory. [Exact input forms](results/query-forms.edn) · [Count operator and scope](../../../stats/README.md) · [Upstream verifier](../../../../stats-ceb/src/datalevin_stats_ceb/verify.clj)

The retained mean is the arithmetic mean of two suite totals following one complete first pass. Query peak RSS is the kernel high-water mark for the entire fresh REPL process, including database mappings, runtime startup and all three passes. Every raw binding records process RSS immediately before and after its call and cumulative peak RSS at return. Those values include memory retained from earlier calls. The raw `/usr/bin/time -l` counters and the sampled RSS time series are also available. [Jolt kernel counters](results/runs/jolt-26048467677f-query/time.txt) · [JVM kernel counters](results/runs/jvm-fc56446e29e0-query/time.txt) · [Comparable totals](results/summary.json)

## Replay

Start in the reporting checkout on macOS with Jolt v0.8.33, the pinned native DLMDB library, a C/C++ compiler and the upstream JVM build prerequisites. Set `JOLT` to the Jolt executable and `DATALEVIN_DLMDB_LIBRARY` to the DLMDB library. These steps build the measured revisions, verify the upstream Git blobs, and run both original loaders and all three query passes. [Jolt and DLMDB setup](../../../../../examples/jolt/README.md) · [Pinned workload files](sources.json)

```sh
export STATS_HARNESS="$PWD/benchmarks/jolt/parity/stats/full"
export STATS_WORK="$(mktemp -d)"
export JOLT_SHA=26048467677f1a92821d3dff8c06b78f57db9d57
export JVM_SHA=fc56446e29e0384e4ce5e373c29b6c524c263255
git worktree add --detach "$STATS_WORK/jolt-src" "$JOLT_SHA"
git worktree add --detach "$STATS_WORK/jvm-src" "$JVM_SHA"
python3 "$STATS_HARNESS/prepare_data.py" "$STATS_WORK/data"
"$STATS_WORK/jolt-src/examples/jolt/full/build" "$STATS_WORK/native"
export DATALEVIN_JOLT_COLUMNS_LIBRARY="$STATS_WORK/native/libdtlv_columns.dylib"
(cd "$STATS_WORK/jvm-src" && clojure -T:build compile-java && clojure -Spath -M:dev > "$STATS_WORK/jvm.cp")

run_jvm() {
  python3 "$STATS_HARNESS/run.py" jvm "$1" --sha "$JVM_SHA" --checkout "$STATS_WORK/jvm-src" \
    --data "$STATS_WORK/data" --database "$STATS_WORK/jvm-store" --results "$STATS_WORK/runs" \
    --jvm-cp "$STATS_WORK/jvm.cp"
}
run_jolt() {
  python3 "$STATS_HARNESS/run.py" jolt "$1" --sha "$JOLT_SHA" --checkout "$STATS_WORK/jolt-src" \
    --data "$STATS_WORK/data" --database "$STATS_WORK/jolt-store" --results "$STATS_WORK/runs" \
    --jolt "$JOLT" --converter "$STATS_WORK/native/import"
}
run_jvm load
run_jolt load
run_jolt query
run_jvm query
python3 "$STATS_HARNESS/compare.py" "$STATS_WORK/data/artifact/workloads/stats_CEB/stats_CEB.sql" \
  "$STATS_WORK/runs" "$STATS_WORK/comparison"
```
