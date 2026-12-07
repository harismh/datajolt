#!/usr/bin/env bash
set -euo pipefail

: "${JOLT:?Jolt executable}"
: "${DATALEVIN_DLMDB_LIBRARY:?DLMDB library}"
: "${PINNED_JVM:?Pinned JVM checkout with compiled JVM classes}"
: "${JVM_CP_FILE:?Path to pinned JVM classpath file}"
: "${STATS_PREPARED:?Path to the prepared STATS fixture}"
: "${OUTPUT:?Directory for captures}"

here="$(cd "$(dirname "$0")" && pwd)"
output="$(mkdir -p "$OUTPUT" && cd "$OUTPUT" && pwd)"
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT

export DATALEVIN_DLMDB_LIBRARY STATS_PREPARED
export ORB_ORIGINAL_SOURCE="$PINNED_JVM/benchmarks/openrulebench/src/openrulebench"
export ORB_JVM_FACTS="$scratch/orb-expected.edn" ORB_JOLT_OBSERVED="$output/orb-observed.edn"
export JOLT_LOADER_TEST_DB="$scratch/api"
export STATS_ORIGINAL_VERIFY="$PINNED_JVM/benchmarks/stats-ceb/src/datalevin_stats_ceb/verify.clj"
export STATS_TABLES_EDN="$scratch/tables.edn" STATS_TRANSACTIONAL_DB="$scratch/stats"
export STATS_TRANSACTIONAL_RESULT="$output/stats-observed.edn"

# JSON uses only EDN-compatible scalar tokens in the prepared manifest.
python3 - "$STATS_PREPARED/tables.json" "$STATS_TABLES_EDN" <<'PY'
import json
import sys

def edn(x):
    if isinstance(x, dict):
        return "{" + " ".join(edn(k) + " " + edn(v) for k, v in x.items()) + "}"
    if isinstance(x, list):
        return "[" + " ".join(map(edn, x)) + "]"
    if isinstance(x, str) or type(x) is int:
        return json.dumps(x, ensure_ascii=False)
    raise ValueError("Unexpected STATS schema field")

with open(sys.argv[1]) as src, open(sys.argv[2], "w") as dst:
    dst.write(edn(json.load(src)) + "\n")
PY

(
    cd "$PINNED_JVM"
    java -Xmx700m -XX:ActiveProcessorCount=2 --enable-native-access=ALL-UNNAMED \
      --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED \
      --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/sun.nio.ch=ALL-UNNAMED \
      -cp "$(cat "$JVM_CP_FILE"):benchmarks/openrulebench/src" \
      clojure.main "$here/orb-jvm.clj" "$ORB_JVM_FACTS"
)
(
    cd "$here/../.."
    "$JOLT" <<'REPL' | tee "$scratch/jolt.log"
(load-file "parity/loader/api.clj")
(doseq [form (read-string (str "[" (slurp "parity/loader/orb-jolt.clj") "\n]"))] (eval form))
(doseq [form (read-string (str "[" (slurp "parity/loader/stats-jolt.clj") "\n]"))] (eval form))
REPL
    grep -q JOLT-LOADER-API-OK "$scratch/jolt.log"
    grep -q 'ORB-JOLT-LOADER-OK 21' "$scratch/jolt.log"
    grep -q STATS-TRANSACTIONAL-REOPEN-OK "$scratch/jolt.log"
)
