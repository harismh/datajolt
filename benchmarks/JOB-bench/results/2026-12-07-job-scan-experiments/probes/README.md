# JOB scan and projection probes

The held-out generator creates an immutable packed schema with independent station, reading and depot IDs. The Python oracle computes expected minima and multiplicities from emitted facts. The Jolt probe executes all cases twice per snapshot, closes it, and reopens it. Each pass includes permuted clauses, dense and sparse matches, local skew, missing readings and duplicate depot bindings. The wide layout uses 8-byte references, including depot IDs above UINT32_MAX.

Run from `benchmarks/jolt` using the Jolt executable and the native libraries built from the revision under test. Keep identical bases, seeds and budgets across revisions.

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
