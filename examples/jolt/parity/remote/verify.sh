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
                    "scope" {:type :datalog :allow #{:read :write}}
                    "journal-wal" {:type :datalog :allow #{:read :write}
                                   :options {:wal? true :wal-durability-profile :strict}}
                    "journal-external" {:type :datalog :allow #{:read :write}
                                        :options {:wal? false}}
                    "kv" {:type :kv :allow #{:read :write}
                          :options {:wal? true :wal-durability-profile :relaxed}}}}
 "reader" {:password "read-only-password"
           :stores {"people" {:type :datalog :allow #{:read}}
                    "kv" {:type :kv :allow #{:read}}}}}
AUTH

start() {
  label=$1
  shift
  if [ "$#" -eq 0 ]; then set -- run -m datalevin.server; fi
  "$JOLT" "$@" "$scratch/stores" 0 "$scratch/auth.edn" > "$scratch/server-$label.log" 2>&1 &
  pid=$!
  i=0
  port=
  while [ -z "$port" ]; do
    if [ "$i" -ge 120 ] || ! kill -0 "$pid" 2>/dev/null; then
      cat "$scratch/server-$label.log" >&2
      exit 1
    fi
    sleep 0.25
    port=$(awk '/^JOLT-REMOTE / {print $3}' "$scratch/server-$label.log")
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
writer_uri="dtlv://writer:test-only-password@127.0.0.1:$port"
"$JOLT" -M parity/remote/idoc-journal.clj exercise "$writer_uri/journal-wal"
"$JOLT" -M parity/remote/idoc-journal.clj external "$scratch/stores/journal-external" \
  "$scratch/journal-ready" "$scratch/journal-committed" > "$scratch/external-writer.log" 2>&1 &
client_pid=$!
"$JOLT" -M parity/remote/idoc-journal.clj exercise "$writer_uri/journal-external" \
  "$scratch/journal-ready" "$scratch/journal-committed"
wait "$client_pid"
client_pid=
JOLT_REMOTE_TEST_URI="dtlv://writer:test-only-password@127.0.0.1:$port/scope" \
  "$JOLT" -M parity/remote/scope-idle.clj commit 17000
stop
start expiry -M parity/remote/scope-idle.clj serve 1000
JOLT_REMOTE_TEST_URI="dtlv://writer:test-only-password@127.0.0.1:$port/scope" \
  "$JOLT" -M parity/remote/scope-idle.clj expire 2500
printf 'Native process restart verified. Logs: %s\n' "$scratch"
