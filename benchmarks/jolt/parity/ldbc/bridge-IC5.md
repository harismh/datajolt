# LDBC SF1 IC5 posting bridge

The original bundled IC5 ran against the closed and reopened native SF1 store
at revision 18 (55,076,359 facts). The original Jolt baseline
`9e26bb7130f71ae2f5036e9f8e59f774550b3e32` matched the complete ordered
20-row typed JVM reference from `fc56446e29e0384e4ce5e373c29b6c524c263255`
in both original CLI phases. The result SHA-256 was
`9b70bee7e301fc7ef0a728f96fe6f22caafaddaa19865ffca1c774b96d646a3d`.
The baseline CSVs record 413,012.029 ms for warmup and 271,354.036 ms for
measurement. Both phases used the original bundled input and query form.

## Where time went

The 2,377 reached people account for 1,402,224 membership postings and
1,276,948 authored-message postings. For 82 people either side exceeded the
previous 2,048 posting bound. Each side fit the 8,192 posting bound before
group expansion. The most skewed sampled owner had 7,332 membership and
5,800 authored-message postings. For that owner, a real Jolt REPL profile
spent 190 ms fetching postings and 1,537 ms fetching and decoding entity
properties. The independent scoped owner test matched all 20 JVM values.

The compact projection reads a reference set from the same entity record and
read transaction as ordinary lookup. It supports the canonical plain and
namespace-map forms for scalar schemas. Ambiguous record prefixes or unknown
schema types use the general EDN reader. The posting and expanded-group
limits still trigger the general join when exceeded. The projection leaves
database records unchanged.

In an instrumented ABBA of eight real owners, the general reader took 2,886
and 2,842 ms. The compact reader took 934 and 1,176 ms, returning equal
bridge tuples. Across 30,937 point reads, it projected 16,992 membership
refs and 2,870 message refs, found 11,075 absent fields, and performed zero
whole-record EDN decodes. In the separate uninstrumented ABBA, the general
reader took 4,141 and 1,857 ms and the compact reader took 1,012 and 839 ms.
Sample order and shared-host load affected these timings.

## Replay

From a clean archive of the production revision, run from
`benchmarks/jolt/parity/ldbc` with Jolt v0.8.33 and
`DATALEVIN_DLMDB_LIBRARY` set to the native library:

```sh
jolt -M bridge-ref-fixture.clj /path/to/new-fixture
jolt -M posting-bridge.clj /path/to/new-fallback-fixture
jolt -M bridge-decode-profile.clj /path/to/sf1 /path/to/profile.edn
```

The first fixture checks plain and compact forms, escaped strings, absent
properties, singleton and many refs, retained reads across a peer write,
and full decode after adding an untyped nested field. The second fixture
checks repeated grouping values, empty buckets and fallback above 8,192
postings. The full original check uses `(load-file "full-cli.clj")` and
`(ldbc-full-parity/verify! "/path/to/sf1" "/path/to/receipt" :warmup ["IC5"])`
in the real REPL. The verifier compares the typed result vector to the
checked-in JVM oracle before writing its receipt.

## Frozen replay

The original CLI warmup at `e9700dfc24107834b9bc5ebbbe86a81ced66016a` used
parameter schedule
`78a0fbacddb0a7c230fdf212308666d182b00fb41c2cc65c824434eb0e8ca7ac`.
All 20 typed rows matched the JVM oracle and the emitted CSV matched the
baseline byte for byte. The query took 221,320.241 ms. The process ran for
225.09 seconds and reached 1,529,413,632 bytes peak RSS. The check was a
single warmup on a shared host. The stage counters above isolate the cost
of reference projection from the variation across full runs.
