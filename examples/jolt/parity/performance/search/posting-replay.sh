#!/bin/sh
set -eu
umask 077
project=$1
index=$2
queries=$3
oracle=$4
jolt=$5
export DATALEVIN_DLMDB_LIBRARY=$6
replay=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
run=$(mktemp -d "${TMPDIR:-/tmp}/jolt-postings.XXXXXX")
mkdir "$run/index"
cp "$index/data.mdb" "$run/index/"
shasum -a 256 "$run/index/data.mdb" "$queries" "$oracle" > "$run/before.txt"
printf 'artifact directory: %s\n' "$run"
cd "$project"
printf '%s\n' "(load-file \"$replay/posting-control.clj\")" \
  "(load-file \"$replay/posting-cache-fixture.clj\")" \
  "(search-posting-control/run-control! \"$run/index\" \"$queries\" \"$oracle\" \"$run/results.ednl\" [:bare :cache :cache :bare :reuse :cache-count])" |
  /usr/bin/time -l "$jolt" repl > "$run/process.log" 2>&1
test "$(wc -l < "$run/results.ednl")" -eq 6
shasum -a 256 "$run/index/data.mdb" > "$run/after.txt"
"$jolt" -M "$replay/posting-check.clj" "$run/results.ednl"
cat "$run/results.ednl"
