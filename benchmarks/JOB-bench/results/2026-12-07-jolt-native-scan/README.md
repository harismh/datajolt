# A Jolt native reference scan on all 113 IMDb JOB queries

The scan compiled in the Jolt REPL retained **80.4% of the current C++ executor’s query throughput**. Linking the same Jolt region ahead of time retained **89.3%**. All three configurations returned the saved JVM answers for every query in every pass. This moves an operator that runs inside real joins on a reopened database. [Per-query results](per-query.csv) · [Implementation](../../../../examples/jolt/full/native-reference-scan/scan.clj)

| Reference scan on the same M4 Pro | Median suite time | Six-run range | Throughput relative to C++ | Peak macOS physical footprint |
|---|---:|---:|---:|---:|
| C++ at `21f32f8d` | **5.039 s** | 5.012–5.127 s | 100% | 237.1 MiB |
| Jolt REPL JIT at `f33c95b1` | **6.266 s** | 6.242–6.310 s | **80.4%** | 240.0 MiB |
| Jolt region linked with Clang at `f33c95b1` | **5.641 s** | 5.629–5.646 s | **89.3%** | 239.3 MiB |

Throughput divides the C++ median time by the alternative’s median time for the same work. The JIT took **1.227 s longer** per suite (24.4%). The linked region took **0.603 s longer** (12.0%). Each run included planning and realizing the results of public `d/q`. The medians of complete process wall time, including startup and exit, were 5.930 s, 7.174 s and 6.536 s respectively. [Process measurements](processes.csv) · [Summaries and source hashes](summary.json)

![Suite query times and additional time over C++ by the number of occupied row positions tested in each query.](scan-throughput.png)

## Which work moved

The region receives a mask of up to 64 occupied row positions. It reads each indicated reference key, tests equality against a single wanted key or membership in a join-key bitmap, and returns the mask of surviving positions. C++ lends the mapped column block and key bitmap, reads their native storage on request, applies the remaining predicates, and consumes the survivors. No column data is copied into managed arrays. The eligibility rule depends on the column width and the physical join plan. [Region loop](../../../../examples/jolt/full/native-reference-scan/scan.clj) · [C++ storage accessors](../../../../examples/jolt/full/native-reference-scan/bridge.cpp) · [Query operator](../../../../examples/jolt/full/query.cpp#L1309)

Jolt v0.8.33 compiled the scalar entry in process with MIR. Its machine-code address and its thread-local status entry were installed before running the queries. Both the caller and the C++ scan worker can invoke that code directly. Access to those two entry addresses uses a v0.8.33 Chez runtime interface. The linked build compiles the C emitted by the same Jolt region with Clang `-O3`. The regular database build continues to use its C++ scan. [REPL installation](../../../../examples/jolt/full/native-reference-scan/install.clj) · [Jolt native regions](https://jolt-lang.net/docs/native-regions.html)

**96 of 113** queries entered the region in a separate coverage run. It processed **14,616,822 blocks**, tested **707,752,276 occupied row positions**, and passed **147,987,959** on to the remaining predicates. The C++ executor took **4.582 s** on those 96 queries, the JIT took **5.812 s**, and the linked region took **5.187 s**. The other 17 took **0.455, 0.453 and 0.452 s** respectively. These are medians of complete query times within each group. [Per-query times and counters](per-query.csv)

The largest difference was on `7c`, which tested 37.1 million references. Its median rose from **49.3 ms** in C++ to **137.1 ms** in the JIT and **105.6 ms** with the linked region. The C++ scan can compare several reference values to one key at once using SIMD. The Jolt loop visits occupied lanes individually and calls small C ABI helpers to locate a lane and read its reference or bitmap word. A separate experiment would be needed to attribute the extra time to SIMD, those calls, or code generation individually. [C++ packed comparisons](../../../../examples/jolt/full/packed_scan.hpp) · [Per-query results](per-query.csv)

## Checks and reproduction

Each mode ran one unmeasured warmup and six measured passes, each in a fresh Jolt REPL. The six rounds used every permutation of the three modes. They ran serially on the same Apple M4 Pro, using a single scratch copy of the **277,878,454-fact** database at revision 21. The C++ warmup created the 23 reference files for that copy. Their sizes and modification times stayed fixed throughout the subsequent runs. All hosts used Jolt v0.8.33. Query timers excluded opening the store, compiling the region and checking answers. Process wall time and footprint included setup. Peak footprint was sampled every 100 ms. [Measurement driver](replay.py) · [Full timing captures](captures.tar.gz)

The verifier independently checked **2,373 answers** from 21 timing and warmup processes against the pinned JVM fixture from `fc56446e`. The separate coverage REPL matched another 113 answers. Each Jolt build also passed **8,192** mask comparisons against independent row-by-row membership tests on a caller and worker thread. These exercised unaligned inputs, holes, missing bitmap pages, partial blocks, bit 63, and the largest 32-bit keys. A public query in the JIT build raised an error before the region was installed and returned the expected answer after installation and reopen. [Independent verifier](verify.py) · [Edge checks](../../../../examples/jolt/full/native-reference-scan/test_scan.cpp) · [Raw results and REPL transcripts](captures.tar.gz)

To reproduce the comparison, use a scratch Jolt IMDb store containing only a quiescent copy of `data.mdb`. Set `JOLT`, `DATALEVIN_DLMDB_LIBRARY` and `DLMDB_INCLUDE_DIR` as described in the transactional loader guide. Run these commands from a port checkout with the experiment and the saved result archives. `BUILD` denotes a scratch build directory, `OUT` a fresh measurement directory, and `STORE` the scratch database. By default the runner builds its C++ control from the pinned Git commit. Supplying the published binary with `--cpp` additionally verifies its exact SHA-256. The Linux library filenames end in `.so`. The archived physical-footprint sampler uses macOS. [Database preparation](../../../../examples/jolt/parity/transactional-job/README.md) · [Binary hashes](summary.json)

```sh
scan=examples/jolt/full/native-reference-scan
report=benchmarks/JOB-bench/results/2026-12-07-jolt-native-scan
sh "$scan/build.sh" "$BUILD/jit" jit
sh "$scan/build.sh" "$BUILD/linked" linked
python3 "$report/replay.py" --out "$OUT" --repo "$PWD" --store "$STORE" \
  --jolt "$JOLT" --dlmdb "$DATALEVIN_DLMDB_LIBRARY" \
  --jit "$BUILD/jit/libdtlv_transactional.dylib" --linked "$BUILD/linked/libdtlv_transactional.dylib" \
  --region-commit f33c95b1a298b099b392c29eb2218cb632ae80fd
```

To verify the published results without the database, extract this report’s `captures.tar.gz` into a fresh directory and run `python3 verify.py EXTRACTED EXTRACTED/coverage.ednl OUTPUT` from this report directory. The verifier uses Python 3.10+ and Babashka. To collect new counters, build with `sh "$scan/build.sh" "$BUILD/trace" jit coverage`. In a Jolt REPL with that library loaded, load `scan.clj` and `install.clj`, call `(install-reference-scan/install!)`, load `coverage.clj`, and call `(reference-scan-coverage/capture! output-path)` with the `JOB_STORE`, `JOB_FORMS` and `JOB_ROWS` environment variables set. Counter collection runs separately from timing.
