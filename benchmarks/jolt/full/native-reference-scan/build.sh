#!/bin/sh
# Build a transactional executor with Jolt's emitted reference scan.
set -eu
if [ "$#" -lt 2 ] || [ "$#" -gt 3 ]; then
  echo "usage: build.sh OUTPUT_DIRECTORY jit|linked [coverage]" >&2
  exit 2
fi
case ${3-} in "") coverage=;; coverage) coverage=-DDTLV_REGION_COVERAGE;; *) exit 2;; esac
: "${JOLT:=jolt}" "${CC:=cc}" "${CXX:=c++}"
: "${DATALEVIN_DLMDB_LIBRARY:?absolute path to the DLMDB library}"
: "${DLMDB_INCLUDE_DIR:?directory containing dlmdb.h}"
src=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
native="$src/../../../../src/native"
mkdir -p "$1"
out=$(CDPATH= cd -- "$1" && pwd)
case "$2" in
jit) kernel="$src/jit.cpp" ;;
linked)
  export DTLV_REGION_SOURCE="$src/scan.clj" DTLV_REGION_OUTPUT="$out/region.c"
  (cd "$src/../.." && "$JOLT" repl <<'JOLT'
(load-file (System/getenv "DTLV_REGION_SOURCE"))
(println "EMITTED-REFERENCE-SCAN" (native-reference-scan/emit! (System/getenv "DTLV_REGION_OUTPUT")))
JOLT
  ) > "$out/emission.log"
  if ! grep -q 'EMITTED-REFERENCE-SCAN jn_' "$out/emission.log"; then
    cat "$out/emission.log" >&2
    exit 1
  fi
  kernel="$out/region.o"
  "$CC" -O3 -std=c11 -fPIC -c "$out/region.c" -o "$kernel" ;;
*) exit 2 ;;
esac
case $(uname -s) in
  Darwin) lib="$out/libdtlv_transactional.dylib"; shared=-dynamiclib ;;
  Linux) lib="$out/libdtlv_transactional.so"; shared=-shared ;;
  *) exit 1 ;;
esac
"$CXX" -O3 -std=c++20 -fPIC -pthread "$shared" -DDTLV_TRANSACTIONAL -DDTLV_JOLT_REFERENCE_SCAN \
  ${coverage:+"$coverage"} -I"$DLMDB_INCLUDE_DIR" -I"$native" "$native/query.cpp" "$src/bridge.cpp" \
  "$kernel" "$DATALEVIN_DLMDB_LIBRARY" -Wl,-rpath,"$(dirname "$DATALEVIN_DLMDB_LIBRARY")" -o "$lib"
if [ "$(uname -s)" = Darwin ]; then
  dep=$(otool -D "$DATALEVIN_DLMDB_LIBRARY" | sed -n '2p')
  if [ "$dep" != "$DATALEVIN_DLMDB_LIBRARY" ]; then
    install_name_tool -change "$dep" "$DATALEVIN_DLMDB_LIBRARY" "$lib"
  fi
fi
echo "$lib"
