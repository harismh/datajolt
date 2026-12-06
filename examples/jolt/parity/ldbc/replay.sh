#!/usr/bin/env bash
set -euo pipefail

: "${JOLT:?Path to Jolt v0.8.33 executable}"
: "${DATALEVIN_DLMDB_LIBRARY:?Path to the DLMDB dynamic library}"
: "${PINNED_JVM:?Pinned Datalevin checkout with compiled JVM classes}"
: "${JVM_CP_FILE:?File containing the pinned JVM classpath}"
: "${OFFICIAL_SF1_STORE:?Path to the existing official JVM SF1 database}"
: "${OUTPUT:?Directory for raw capture}"

export DATALEVIN_DLMDB_LIBRARY
here="$(cd "$(dirname "$0")" && pwd)"
output="$(mkdir -p "$OUTPUT" && cd "$OUTPUT" && pwd)"
jvm_cp="$(cat "$JVM_CP_FILE")"
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT

(
    cd "$PINNED_JVM"
    java -Xmx700m -XX:ActiveProcessorCount=2 --enable-native-access=ALL-UNNAMED \
      --add-opens=java.base/java.lang=ALL-UNNAMED \
      --add-opens=java.base/java.nio=ALL-UNNAMED \
      --add-opens=java.base/java.util=ALL-UNNAMED \
      --add-opens=java.base/sun.nio.ch=ALL-UNNAMED \
      -cp "$jvm_cp:$PINNED_JVM/benchmarks/LDBC-SNB-bench/src:$PINNED_JVM/benchmarks/LDBC-SNB-bench/test" \
      clojure.main "$here/jvm.clj" "$OFFICIAL_SF1_STORE" "$scratch/jvm" "$output" "$here/sf1-recorded-jvm-rows.edn"
    absolute_cp="$(python3 -c 'import os,sys; print(os.pathsep.join(map(os.path.abspath,sys.argv[1].split(os.pathsep))))' "$jvm_cp")"
    cd "$PINNED_JVM/benchmarks/LDBC-SNB-bench"
    java -Xmx700m -XX:ActiveProcessorCount=2 \
      -cp "$absolute_cp:src:test" clojure.main "$here/auxiliary.clj" "$output"
)
(
    cd "$here/../.."
    export LDBC_PARITY_DRIVER="$here/jolt.clj" LDBC_PARITY_OUTPUT="$output" LDBC_PARITY_SCRATCH="$scratch"
    "$JOLT" <<'REPL' | tee "$scratch/jolt-repl.log"
(load-file (System/getenv "LDBC_PARITY_DRIVER"))
REPL
    grep -q LDBC-JOLT-OK "$scratch/jolt-repl.log"
)
