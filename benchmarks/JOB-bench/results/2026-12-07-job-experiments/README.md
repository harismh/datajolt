# JOB scan and projection probes

The held-out generator creates an immutable packed schema with independent station, reading and depot IDs. The Python oracle computes expected minima and multiplicities from emitted facts. The Jolt probe executes all cases twice per snapshot, closes it, and reopens it. Each pass includes permuted clauses, dense and sparse matches, local skew, missing readings and duplicate depot bindings. The wide layout uses 8-byte references, including depot IDs above UINT32_MAX.

Run from `examples/jolt` using the Jolt executable and the native libraries built from the revision under test. Keep identical bases, seeds and budgets across revisions.

```sh
packet=/absolute/path/to/this/directory
scratch=$(mktemp -d)
mkdir "$scratch/spill"
python3 "$packet/held-out.py" "$scratch/one-million" 93 1146880
python3 "$packet/held-out.py" "$scratch/three-million" 148 3145728
python3 "$packet/held-out.py" "$scratch/wide" 271 1183744 --wide
python3 "$packet/held-out.py" "$scratch/headroom" 777 1146880 --dense-limit 74
export DATALEVIN_DLMDB_LIBRARY=/absolute/path/to/dlmdb/library
export DATALEVIN_JOLT_COLUMNS_LIBRARY=/absolute/path/to/built/transactional/library
export DATALEVIN_JOLT_SPILL_DIR="$scratch/spill"
JOLT=/absolute/path/to/jolt
for layout in one-million three-million wide headroom; do
  export GEN_DB="$scratch/$layout"
  export DATALEVIN_JOLT_REF_INDEX_DIR="$scratch/index-$layout"
  mkdir "$DATALEVIN_JOLT_REF_INDEX_DIR"
  for cap in 1048576 33554432; do
    export DATALEVIN_JOLT_CANDIDATE_BYTES="$cap"
    printf '(load-file "%s/held-out.clj")\n' "$packet" | "$JOLT" repl
  done
done
export GEN_DB="$scratch/one-million"
export GEN_TXN="$scratch/transactional"
export DATALEVIN_JOLT_CANDIDATE_BYTES=1048576
export DATALEVIN_JOLT_REF_INDEX_DIR="$scratch/index-one-million"
printf '(load-file "%s/history.clj")\n' "$packet" | "$JOLT" repl
printf '(load-file "%s/errors.clj")\n' "$packet" | "$JOLT" repl
```

`history.clj` checks a pinned LMDB reader before and after a writer commits on another thread. It then verifies the newer revision and value. `errors.clj` puts a failing local predicate before or after the split and reruns the same valid query after each error. The native regression covers raw row order, synchronous publication, cap-driven serial fallback, the mask-induced spill cliff and simultaneous failures in both halves.

## Operator results

### JOLT-122 · Downstream projection

A single first-pass packed reference projection was fused when it had no existing input domain. Bound and other projections still have the original short-circuiting code path. Two baseline retained profiles measured 197–198 ms in this eligible projection over 113 queries. The prototype hit 186 first-pass publications per JOB pass. Two exploratory fresh 32 MiB JOB runs were 6.95 and 7.31 s, versus 6.48 and 6.92 s in the corresponding baseline rounds. The broader earlier publication attempt took 6.966 and 6.963 s versus 6.789 and 6.831 s in those earlier retained controls. [JOLT-108 operator record](../2026-12-07-job-operators/README.md)

### JOLT-123 · Local posting density

The existing global directory gate samples about 512 positions. After zone pruning, the prototype used counts for selected hash buckets and surviving scan rows to choose per 65,536-row directory tile. The JOB trace had 126 sampling calls, 9,457 posting decisions and 218 scan decisions per cap. The 3,145,728-row held-out layout used both sources under a single anchor. A compatibility follow-up chose postings on equal estimated cost and passed the prepared index callback checks. The original prototype's two exploratory 32 MiB JOB runs took 6.85 and 7.13 s with the same 6.48 and 6.92 s controls.

### JOLT-124 · Parallel packed scan

The first scan prototype split candidate storage across both halves. It left residual checks and publication on the caller thread. At 32 MiB it used 300–302 MiB charged process memory compared with 268–278 MiB in the corresponding controls, with similar elapsed time.

The bitmap variant moved safe residual checks into the worker and reserved one bit per row in the later half from the existing candidate allowance. The worker receives immutable packed bytes and reads no LMDB transaction or cursor APIs. The caller holds the reader scope until the worker has joined and publishes in row order. The 1 MiB JOB trace found six groups where reserving a bitmap caused a spill even though the candidate row payload fit the full cap. The spill-aware variant samples at most 512 qualifying positions when the mask claims a material share of the cap. The independent 257,405-row case spilled eight times with a 71,680-byte mask at 1 MiB. The guard chose serial evaluation in all eight cases and kept the rows in memory. At 32 MiB both bitmap variants ran those scans in parallel.

The 3,145,728-row dense case took 341.68 ms over eight executions at 32 MiB with the baseline and 305.53 ms with the spill-aware bitmap. At 1 MiB the respective times were 364.61 and 296.04 ms. The near-cap case with eight avoided spills took 82.41 ms with the unguarded bitmap and 92.43 ms with the guard in a single exploratory pass. Those held-out timings describe the recorded processes and are sensitive to run order. The wide fixture triggered no workers. The frozen JOB comparison measures elapsed query time and process physical footprint in separate fresh REPLs.
