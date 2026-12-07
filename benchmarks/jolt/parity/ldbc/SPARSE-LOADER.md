# Transactional SF1 sparse loader

The replay feeds all 18 original SF1 Datom constructors into public
`d/fill-db` with `d/*sparse-fill*` bound. It uses the original declared
schema, options, table order, IDs and Date values. Each call publishes one
native DLMDB write transaction and reports the number of input Datoms and
the number of distinct EAVs currently visible. Table admissions are the
commit boundaries.

The sparse layout uses the ordinary AVE keys and stores the revision with
each entity's EAV record. An update keeps the prior record for older
snapshots. The loader takes a bounded entity batch, seeds the normal
transaction logic with the touched entities and their native unique
owners, and writes exact per-attribute counts from the resulting changes.
It stages its input so that native map growth can retry a transaction
without repeating the CSV constructors. It uses synchronous DLMDB on the
original SF1 options.

Current snapshots use native AVE seeks and cursor-backed scans. Bound
entities use sparse EAV point reads. Old point views can borrow a fresh
reader and select the visible record version. Historical scans and
attributes with keys that exceed the AVE key length use a streamed EAV
fallback. Bounded ordinary point writes support explicit entity maps and
explicit add/retract operations. More general writes, including explicit
write scopes, retain the existing materialized transaction path.

## Replay

Run from `benchmarks/jolt/parity/ldbc`, with its pinned Jolt time dependency,
Jolt v0.8.33 and a matching `DATALEVIN_DLMDB_LIBRARY`. Set `SF1_DATA` to the
original dataset root and `JOLT` to the executable.

```sh
fixture=$(mktemp -d)
"$JOLT" sparse-test.clj "$fixture/tiny"
"$JOLT" sparse-replay.clj "$SF1_DATA" "$fixture/sf1"
```

The first driver is a bounded Date, duplicate, unique, late-batch abort,
ordinary/explicit write and historical-view regression. The full driver
expects 55,076,359 distinct EAVs after revision 18, then closes and reopens.
The original source has 55,085,334 Datoms. Its JVM and Jolt typed constructor
streams have identical SHA-256
`3521510a1e6e1fcf246117fbabfcb79be0b66195bf5498f6dfab7e5b90c9be8c`.

Run `sparse-typed-control.clj PINNED_JVM_DB jvm.edn` with the built
JVM checkout at `fc56446e29e0384e4ce5e373c29b6c524c263255`. The JVM
control exports six complete typed entity datom sets. Compare them in a
separate Jolt process with `sparse-typed-control.clj "$fixture/sf1" jolt.edn jvm.edn`.
The Jolt control requires the whole-entity snapshot enumerator to stay
unused. The comparison covers identity seeks and returned typed EAV values.

For the large mutation check, make a writable copy of the closed SF1
store and invoke `sparse-full-mutation.clj` on the copy. It writes one
person property and checks old, pinned, live prepared, and closed and
reopened reads with whole-store materialization disabled. The full 21-query
and benchmark harness results are tracked separately on JOLT-38.

## Verified full run

The original load processed 55,085,334 Datoms in 18 admissions and
reopened revision 18 with 55,076,359 distinct EAVs. The loader took
2,036.15 seconds wall time with 4,322,689,024 bytes maximum RSS and a
22,027,304,960-byte DLMDB data file. A separate process from the frozen
reader archive returned six complete typed entity datom sets and all
151 sampled EAVs matched the pinned JVM byte for byte. A reflink copy of
the full store passed a point write and all retained-read checks with
whole-entity enumeration disabled.

[Verification receipt](sparse-full-verified.edn) ·
[All 18 admission counts](sparse-full-load.log) ·
[Typed JVM-matching samples](sparse-typed-verified.edn)
