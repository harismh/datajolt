#!/bin/sh
set -eu

: "${JOLT:?absolute path of the Jolt executable}"
: "${DATALEVIN_DLMDB_LIBRARY:?absolute path of the native DLMDB library}"
cd "$(dirname "$0")/../.."
scratch=$(mktemp -d "${TMPDIR:-/tmp}/jolt-remote-check.XXXXXX")
pid=
client_pid=
stop() {
  if [ -n "$client_pid" ]; then kill -KILL "$client_pid" 2>/dev/null || true; wait "$client_pid" 2>/dev/null || true; client_pid=; fi
  if [ -n "$pid" ]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; pid=; fi
}
trap stop EXIT
trap 'exit 1' INT TERM

cat > "$scratch/auth.edn" <<'AUTH'
{"writer" {:password "test-only-password"
           :stores {"people" {:type :datalog :allow #{:read :write}
                              :options {:wal? true :wal-durability-profile :strict}}
                    "kv" {:type :kv :allow #{:read :write}
                          :options {:wal? true :wal-durability-profile :relaxed}}}}
 "reader" {:password "read-only-password"
           :stores {"people" {:type :datalog :allow #{:read}}
                    "kv" {:type :kv :allow #{:read}}}}}
AUTH

start() {
  "$JOLT" run -m datalevin.server "$scratch/stores" 0 "$scratch/auth.edn" > "$scratch/server-$1.log" 2>&1 &
  pid=$!
  i=0
  port=
  while [ -z "$port" ]; do
    if [ "$i" -ge 120 ] || ! kill -0 "$pid" 2>/dev/null; then
      cat "$scratch/server-$1.log" >&2
      exit 1
    fi
    sleep 0.25
    port=$(awk '/^JOLT-REMOTE / {print $3}' "$scratch/server-$1.log")
    i=$((i + 1))
  done
}
start seed
"$JOLT" -M parity/remote/client.clj "$port" seed
"$JOLT" -M parity/remote/client.clj "$port" disconnect > "$scratch/disconnect.log" 2>&1 &
client_pid=$!
i=0
while ! grep -q '^JOLT-REMOTE-DISCONNECT-STAGED$' "$scratch/disconnect.log"; do
  if [ "$i" -ge 120 ] || ! kill -0 "$client_pid" 2>/dev/null; then cat "$scratch/disconnect.log" >&2; exit 1; fi
  sleep 0.25
  i=$((i + 1))
done
kill -KILL "$client_pid"
wait "$client_pid" 2>/dev/null || true
client_pid=
cat "$scratch/disconnect.log"
"$JOLT" -M parity/remote/client.clj "$port" reopen
stop
start reopen
"$JOLT" -M parity/remote/client.clj "$port" reopen
printf 'Native process restart verified. Logs: %s\n' "$scratch"
