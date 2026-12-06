# Bounded write scopes on the full native TPC-C store

A full one-warehouse strict WAL seed contains 5,702,172 facts. The older
transport at `336d40d18ac4eee09e81651c29fad28fb0bfd2c2` timed out after
300 seconds waiting for its first write-scope reply. Its WAL stayed at
481,636,198 bytes. A direct native probe on an independent copy printed
the retained revision and entered reader retirement without reaching
native begin. This reproduced the delay without a socket.

The bounded native route activates an ordinary store's revision history
at its current revision. Ordinary rows retain their original format
until first changed. A mutation writes the old entity at its history
position, updates the current entity and existing indexes, and advances
the database revision in the same native transaction. Indexable writes
gather their touched entities and existing identity owners with exact
probes. The existing materialized transaction path handles mutations
whose required index probes cannot be bounded. Old entity point reads
use revision history. For historical AVE reads, the transaction records
the keys of retracted indexed facts. An exact lookup, range or seek
combines matching live and retired keys and checks each candidate against
the requested entity revision. The database records the revision interval
covered by this index. Earlier snapshots and attributes with unencodable
keys use the entity scan. Storage grows with modified entity revisions
and distinct retracted index keys.

The server enables this route when opening supported ordinary stores.
Existing sparse and typed-column stores keep their own formats.
Documents with native IDoc, vector searches and full-text indexes keep
their existing transaction implementations.

## Verified controls

Production source `8b8cfebad5ece43117da927f18d6d87ccdcc083b`.
The original pinned JVM source was
`fc56446e29e0384e4ce5e373c29b6c524c263255`.

A Jolt v0.8.33 full-seed probe retained revision 9, then started an
explicit transaction in **17.959 ms** and staged the warehouse write and
a TPC-C order with a unique reference to a temporary ID in **35.026 ms**.
The probe made whole-entity enumeration throw, verified read-your-writes,
and explicitly rolled back.

The original 20-transaction one-terminal driver passed all three of its
accounting invariants on the reopened native server and pinned JVM
warehouse. It matched the operation counts, nine committed NewOrders,
district payment counts and amounts, and customer payment counts and
amounts. This schedule exercised eight payments, nine NewOrders, two
order-status calls and one delivery. The original five-handler
[JOLT-64 control](README.md) separately covered StockLevel.

| Full-seed 20-transaction run | Measured driver seconds | Whole client process seconds | Client maximum RSS bytes |
| --- | ---: | ---: | ---: |
| Native Jolt over loopback | 23.689295 | 155.77 | 239,697,920 |
| Pinned JVM embedded reference | 2.040161208 | 132.37 | 445,956,096 |

These are functional replay timings collected while the host was shared.
The native WAL grew to 482,586,788 bytes. The archived native setup also
passed the loopback prepared-read, rollback on client death, and fresh
server reopen checks. The targeted history replay tested stored legacy
rows, intermediate transaction views, independent retained readers
across commits, uniqueness conflict and retry, abort, and old entity and
query reads after closing the original connection.

[Native driver receipt](tpcc-native20.edn) ·
[Pinned JVM driver receipt](tpcc-jvm20.edn)

## Reproduce

From `examples/jolt` with the Jolt native library available:

```sh
jolt -M parity/remote/bounded-history.clj /absolute/fresh-small-test
jolt -M parity/remote/tpcc-bounded-start.clj /absolute/closed-w1-seed-copy
jolt -M parity/remote/compare-tpcc.clj /absolute/native.edn /absolute/jvm.edn
```

For the full-seed driver, use the checked-in
`examples/jolt/parity/tpcc/driver.clj` with `TPCC_WAREHOUSES=1`,
`TPCC_THREADS=1`, `TPCC_WARMUP=0`, `TPCC_TXNS=20` and a fresh seed copy
per engine. Pass `TPCC_URI` to the native server seeded below its
`tpcc` store name. Pass `TPCC_STORE` for the pinned JVM local seed.

An embedded native run can explicitly enable the same route on its closed
disk clone before launching the unchanged driver. Open the clone with
`d/get-conn`, call `d/enable-bounded-remote-writes!`, and close it.
Then use `TPCC_STORE` and omit `TPCC_URI`. The bounded-start replay also
performs this setup. Read views captured through ordinary `d/db`
retain their revision across commits and close. Intermediate write
transaction views belong to the active write scope.

The published one-warehouse, one-terminal native control started from
the same revision with 1,000 warmups and 10,000 requested measured
transactions. The server published its ready port at 18:04:26 JST.
At 18:08:31 JST its WAL was 520,443,012 bytes, up 38,806,814 bytes
from the pristine seed. This records live committed work during
startup and leaves the complete run in JOLT-62.

## Concurrent Stock-Level on two full warehouses

Jolt `bec3aca6c86ddb5c53fab4d20a455b1886408c8f` and JVM
`fc56446e29e0384e4ce5e373c29b6c524c263255` each opened two clients
against a separate server seeded with all 1,098,600 rows. The original
Stock-Level handler returned 14 low-stock items in district 1. A second
client changed item 60524's home quantity from 39 to 1. Both handlers
then returned 15. Running the same handler on the native reader's
pre-commit snapshot still returned 14. [Result and per-process measurements](stock-snapshot-bec3aca6-fc56446e.json)

Set `TPCC_STORE` to the server URI for a fresh seed copy. In a project
with the original TPC-C benchmark on its classpath, run
`jolt tpcc-stock-snapshot.clj historical jolt.edn` or
`clojure -M tpcc-stock-snapshot.clj reference jvm.edn`.
