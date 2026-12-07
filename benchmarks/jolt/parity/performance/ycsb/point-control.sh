#!/bin/sh
set -eu
umask 077
repo=$1
jolt=$2
export DATALEVIN_DLMDB_LIBRARY=$3
mode=${4:-ab}
test "$mode" = ab || test "$mode" = diagnostic
revision=109f5945a0cca1ed9e09d940d3bdceaa67969cba
run=$(mktemp -d "${TMPDIR:-/tmp}/jolt-point-control.XXXXXX")
git -C "$repo" archive "$revision" src benchmarks/ycsb-bench > "$run/source.tar"
tar -xf "$run/source.tar" -C "$run"
cp "$repo/benchmarks/jolt/parity/performance/ycsb/point-control.clj" "$run/"
cd "$run"
printf '%s\n' '{:paths ["src" "benchmarks/ycsb-bench/src"]}' > deps.edn
password=$(openssl rand -hex 16)
printf '{"probe" {:password "%s" :stores {"kv-c" {:type :kv :allow #{:read :write} :options {:wal? true :wal-durability-profile :strict}}}}}\n' "$password" > auth.edn
touch server.log
"$jolt" run -m datalevin.server "$run/db" 0 "$run/auth.edn" > server.log 2>&1 &
server=$!
trap 'kill "$server" 2>/dev/null || true' EXIT
i=0
while [ "$i" -lt 100 ]; do
  port=$(awk '/^JOLT-REMOTE 1 / {print $3}' server.log)
  [ -z "$port" ] || break
  kill -0 "$server"
  sleep .1
  i=$((i + 1))
done
test -n "$port"
printf 'artifact directory: %s\n' "$run"
if [ "$mode" = diagnostic ]; then flag=true; rows=9; else flag=false; rows=12; fi
printf '%s\n' '(load-file "point-control.clj")'   "(ycsb-point-control/run! \"dtlv://probe:$password@127.0.0.1:$port/kv-c\" \"result.ednl\" 5000 1000 $flag)"   '(shutdown-agents)' | /usr/bin/time -l "$jolt" repl > client.log 2>&1
test "$(wc -l < result.ednl)" -eq "$rows"
cat result.ednl
