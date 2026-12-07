# Native loopback Datalevin

Jolt v0.8.33 runs the server and clients in separate native processes. The
server opens and owns the DLMDB environments and WAL files. Public
`datalevin.core` Datalog and KV calls select remote transport when given a
`dtlv://` URI. Each open handle owns an authenticated TCP connection.
Multiple handles can share one named store.

## Launch

Run from `benchmarks/jolt`, with `DATALEVIN_DLMDB_LIBRARY` set to the
absolute path of the native library.

```sh
jolt run -m datalevin.server /absolute/store-root 0 /absolute/access.edn
```

The first ready line is `JOLT-REMOTE 1 PORT`. A fixed port can replace
`0`. Bind and connect use IPv4 loopback. The authorization file supplies
all accounts and named store permissions.

```edn
{"benchmark" {:password "fixture-only-secret"
              :stores {"tpcc" {:type :datalog :allow #{:read :write}}
                       :all {:prefix "idoc-bench-" :type :datalog
                             :allow #{:read :write}
                             :options {:wal? true :wal-durability-profile :strict}}}}
 "reader" {:password "read-fixture-secret"
           :stores {"tpcc" {:type :datalog :allow #{:read}}}}}
```

Use `dtlv://benchmark:fixture-only-secret@127.0.0.1:PORT/tpcc` for an
existing strict TPC-C seed placed at `STORE_ROOT/tpcc`. Copy the closed
DLMDB and WAL together before starting the server. The original IDoc
`:dtlv-uri` option accepts the URI without a database path and appends its
own name. YCSB uses a dedicated per-API root and prefix authorization for
`ycsb-1`, `ycsb-2` and subsequent phase stores. Set the grant type to
`:kv` or `:datalog`. Grant-level storage options take precedence over
client storage options. Only write-capable clients can create stores or
send storage options. A store's API type is persisted on first open.

Each handle uses an authenticated owner connection. A KV handle with a
read pool larger than one opens additional authenticated reader sessions.
Stateless KV reads can share that pool. Prepared operations and writes
stay on their owning session. The Datalog YCSB driver opens a separate
single-connection handle per worker. Set
`:client-opts {:pool-size 1 :read-cache-limit 0 :time-out MILLISECONDS}`
to override its socket timeout. The default is 300,000 ms and can be set
with `DATALEVIN_JOLT_REMOTE_TIMEOUT_MS`. The server holds a write scope
on its original transaction thread and releases it on connection loss.
The server allows 300 seconds between reads in a write scope. On expiry
it closes the connection and rolls back the scope. The idle timeout for
an authenticated connection outside a scope is one hour.

## Operations and protocol

Datalog supports retained snapshots, `with-db`, `q`, prepared queries,
entities, pull, point and range Datoms, analyze, transactions and explicit
abort. A prepared query keeps a server-side handle and sees current data
when used outside an explicitly pinned scope. The public transaction
report reconstructs native client Datoms and revisioned views.
A write acknowledgement is sent after the server-side operation returns.
Closing the last handle waits for the local store close before replying.

Named KV operations include prepared get, range and first-N reads,
transactional puts/deletes and callback updates. The callback runs in the
client and returns a value while the server retains the local atomic KV
update. A callback failure or disconnect aborts the update. The server
accepts only value data and its explicitly supported operations.

The native protocol is `JLT1`, version 1. Ordinary frames contain a big-endian
four-byte magic value, a four-byte payload length and UTF-8 EDN. Peers can
also negotiate a binary response for keyed KV range pages containing
string vectors. [Range frame and replay](../ycsb/range-KV-E.md)

The payload limit is 16 MiB, with an 8 KiB login limit and bounded collection
nesting. Read and prepared handles belong to their socket. The server
keeps up to 1,024 retained snapshots and 128 prepared handles of each
kind per socket, evicting the oldest as needed. Reconnect creates a
fresh session. An interrupted response can leave the client unsure
whether a write committed. The client makes no automatic write retries.
The transport uses plaintext loopback credentials and is intended for
isolated local benchmarks. Async writes, remote bulk fill and JVM wire
interoperability remain outside this protocol.

The pinned JVM server at `fc56446e29e0384e4ce5e373c29b6c524c263255`
accepted a native-issued original Transit authentication frame, format
`0x01`, and sent a 60-byte reply using Nippy format `0x02`. The original
JVM client rejected the Jolt response frame, and the Jolt client could
not establish its versioned session with the original JVM. This
establishes the wire boundary independently of the native workload
runs. See `jvm-peer.clj` and `transit-probe.clj`.

## Verify

Set `JOLT` and `DATALEVIN_DLMDB_LIBRARY` to absolute paths and run
`verify.sh`. It checks login failure, store permission, independent
peers, prepared reads, Datalog commit and abort, historical visibility,
KV batch rollback and callback abort, strict/relaxed WAL metadata, a
client killed inside a staged write, and reopening the committed stores
in a fresh server process.

The IDoc checks exercise concurrent old and scoped reads, projected
documents, revision expiry and bulk transactions. They also open a
second writer process against the non-WAL test store and verify that a
reader keeps its original results across the intervening commit.

The scope checks hold a staged write idle for 17 seconds, then verify the
commit from a fresh client. A second server shortens its scope timeout to
one second. The test checks that expiry closes the session, rolls back the
staged write and releases the writer for a new connection.

`workloads.clj` runs small original benchmark entry points from a Jolt
project containing the repository `src` and the `src` directories for
`host-control`, `ycsb-bench`, `idoc-bench` and `tpcc-bench`. Pass
`kv`, `datalog`, `idoc` or `tpcc`, the URI base and an EDN report
file. The original YCSB runner receives only an external store lifecycle
and still runs its generated operations and final value audit. The
original TPC-C five-handler fixture also accepts a remote URI through
`TPCC_STORE`. The full original remote matrices are tracked in JOLT-62.

The bounded runs at `336d40d18ac4eee09e81651c29fad28fb0bfd2c2` passed
original YCSB KV-A and Datalog-E with 24 starting records, eight warmups
and 30 measured operations each. Both original value audits passed.
Original remote IDoc verified all 40 measured operations on 64 records
after 10 warmups, with trace results for all five query shapes. The
original five TPC-C handlers returned the pinned JVM fixture's exact
EDN values, including the invalid-item abort and reopened order state.
[Recorded results](receipt.edn)

For the crossed-peer control, run `jvm-peer.clj serve JVM_PORT JVM_ROOT`
under pinned JVM `clojure.main` with its original compiled Java classes
and dependencies. Keep its input open while running
`jolt -M parity/remote/transit-probe.clj JVM_PORT REPLY.nippy` from
`benchmarks/jolt`. Then use pinned JVM `jvm-peer.clj decode REPLY.nippy`
to check the authentication reply, and `jvm-peer.clj probe NATIVE_PORT`
to check the opposite peer direction.

The original TPC-C one-warehouse, one-terminal driver completed 1,000
warmups and 10,000 measured transactions on separate Jolt `d5c3a1ff`
and JVM `fc56446e` servers. Both passed the original accounting checks.
[Full results](../tpcc/README.md#separate-native-and-jvm-servers) ·
[Full-seed write scopes and historical reads](BOUNDED-TPCC.md)
