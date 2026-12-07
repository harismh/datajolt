#!/bin/sh
set -eu

repo=$(cd "$(dirname "$0")/../../../.." && pwd)
build=$1
mkdir -p "$build"
: "${DATALEVIN_DLMDB_LIBRARY:?absolute path to the DLMDB library}"
: "${DLMDB_INCLUDE_DIR:?directory containing dlmdb.h}"
cxx=${CXX:-c++}

"$cxx" -std=c++20 -O3 "$repo/examples/jolt/full/import.cpp" -o "$build/import"
case $(uname -s) in
  Darwin)
    library="$build/libdtlv_transactional.dylib"
    "$cxx" -std=c++20 -O3 -pthread -DDTLV_TRANSACTIONAL -dynamiclib -I"$DLMDB_INCLUDE_DIR" \
      "$repo/examples/jolt/full/query.cpp" "$DATALEVIN_DLMDB_LIBRARY" -o "$library"
    link_name=$(otool -D "$DATALEVIN_DLMDB_LIBRARY" | sed -n '2p')
    if [ "$link_name" != "$DATALEVIN_DLMDB_LIBRARY" ]; then
      install_name_tool -change "$link_name" "$DATALEVIN_DLMDB_LIBRARY" "$library"
    fi
    ;;
  Linux)
    library="$build/libdtlv_transactional.so"
    "$cxx" -std=c++20 -O3 -pthread -DDTLV_TRANSACTIONAL -shared -fPIC -I"$DLMDB_INCLUDE_DIR" \
      "$repo/examples/jolt/full/query.cpp" "$DATALEVIN_DLMDB_LIBRARY" \
      -Wl,-rpath,"$(dirname "$DATALEVIN_DLMDB_LIBRARY")" -o "$library"
    ;;
  *) exit 1 ;;
esac
printf '%s\n' "$library"
