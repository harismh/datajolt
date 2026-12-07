# DataScript fill-stage diagnosis

This is a bounded diagnostic of the Jolt `init-db` fill using the same 20,000-person, 100,000-Datom input as [the paired write probe](write-report.md). Jolt source is `601803481316f33430ee5fb7cf2cafc2705ba26c`; input SHA-256 is `ee9e3e3a2cd560d8095991ae3b18b837b893454a6ec1019d33e289ef06fb7b11`. The original public fill took about 2.4–2.8 seconds in these runs, against original JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` at 92–115 ms for a warmed fill. Every instrumented run returned exactly 100,000 EAV triples.

## Results

Three fresh public `init-db` calls ran in one Jolt process with datoms built once outside the timer. Profile clocks wrap whole batch-level expressions; there are no per-Datom timers. The two wrapper totals (`write-materialized` and `public-init`) contain their nested stages, so do not sum them with the component rows.

| Stage | Run 1 | Run 2 | Run 3 |
|---|---:|---:|---:|
| Public `init-db` | 2,765.975 ms | 2,582.715 ms | 2,675.656 ms |
| Entire `write-materialized-forms!` work | 2,452.380 ms | 2,322.549 ms | 2,423.098 ms |
| `index-changes!` | 1,603.192 ms | 1,551.915 ms | 1,617.397 ms |
| `tx/apply-tx` | 356.963 ms | 350.917 ms | 364.420 ms |
| `store-entity!` loop | 287.500 ms | 257.563 ms | 264.925 ms |
| in-memory AVE reduction | 153.723 ms | 131.744 ms | 144.372 ms |
| EDN spool write | 104.770 ms | 103.289 ms | 114.896 ms |
| EDN batch reads | 114.143 ms | 105.848 ms | 110.860 ms |
| document-index maintenance | 13.918 ms | 8.251 ms | 9.038 ms |
| ranked-index maintenance | 5.285 ms | 0.139 ms | 0.157 ms |

`index-changes!` is the largest measured component: 1.55–1.62 seconds, about 66% of the enclosing materialized-write stage. In this fixture, the schema leaves all five projected attributes indexable. The instrumented source shows `index-changes!` reducing over the transaction changes and calling `maintain-index!`; for each ordinary indexed fact, `maintain-index!` constructs its AVE key and stores the encoded fact through LMDB. This attributes most of the extra time to AVE index writes during ingestion. `store-entity!` then writes the 20,000 changed entity maps. The probe identifies where the time is spent; it makes no performance change.

There are 26 batch calls through `write-materialized-forms!`: one empty initial pass plus 25 batches for 100,000 facts at batch size 4,096. `tx/apply-tx` processed 100,000 forms across those calls. Staging wrote the converted forms to a temporary EDN file once and read back 25 batches. Spool plus parse cost about 210–220 ms, substantially below AVE maintenance. Public fill minus spool, parse, and the enclosing materialized writes leaves roughly 80–95 ms for surrounding transaction setup, dispatch and other work. WAL was disabled and the database was in memory, so these measurements do not include a durability or fsync cost.

The pinned JVM measured a first public fill of 331.271 ms and warmed fills of 115.106 and 91.772 ms. JVM internal stage times are unmeasured. Its exact results are in [the JVM stage artifact](write-jvm-stage.edn). The same Jolt and JVM triple checks, open/init/add-one controls, and the string-tempid caveat are in [the paired write report](write-report.md).

## Replay and provenance

The checked-in [runner](fill-profile.jolt) reads its helpers from the current evidence checkout and takes `DATALEVIN_ROOT`, `DATALEVIN_PEOPLE20K_EDN`, and `DATALEVIN_FILL_OUTPUT`. To run it against frozen Jolt code, create a private checkout from revision `601803481316f33430ee5fb7cf2cafc2705ba26c`, apply [the instrumentation patch](fill-stage-instrumentation.patch) with `patch -p1`, then run the Jolt v0.8.33 executable from that project's directory with `DATALEVIN_DLMDB_LIBRARY` configured. Run from the patched frozen project, with its pinned native DLMDB library and Jolt compiler available. Set `evidence` to the checkout containing this report:

```sh
evidence=/absolute/path/to/evidence-checkout
export DATALEVIN_ROOT="$evidence"
export DATALEVIN_PEOPLE20K_EDN=/absolute/path/to/people20k.edn
export DATALEVIN_FILL_OUTPUT=/tmp/fill-stage-runs.edn
export DATALEVIN_DLMDB_LIBRARY=/absolute/path/to/libdlmdb.dylib
jolt run "$evidence/benchmarks/jolt/parity/performance/datascript/fill-profile.jolt"
```

The instrumentation was applied to exact frozen source blobs: `src/datalevin/core.jolt` SHA-256 `c430b14ea7581feb6e2cf1c42a2622b7c564975d661c41d3dc6122476b5608cb`; `src/datalevin/jolt/bulk.cljc` SHA-256 `3f4c2c80391b2d4cbc650a0657910385a078a2beabf8d374ec60964f38854a02`. I applied the checked-in patch with `patch -p1` to a clean copy of those two blobs; the resulting SHA-256 values matched the instrumented runtime files (`0eb43356586bfdb30825a3e454aceed071b45e2ce6029f3022be5d5c8b5048c8` and `18d08200b4a51e82f7151461793c9cf979a64cefd975c3b11b7e5911ed3937b3`). The patch is diagnostic only; production sources were not changed.

Raw per-run counts and timings are preserved in [fill-stage-runs.edn](fill-stage-runs.edn). This probe was run with Jolt v0.8.33, `DATALEVIN_DLMDB_LIBRARY` set, and the same seed data as the public comparison.

A separate clean Jolt process loaded the verified instrumented blobs and ran the standalone runner three more times. AVE index work took 1.460, 1.690 and 1.457 s, or 64.2–67.5% of materialized-write time. Each call returned all 100,000 triples. [Independent standalone replay](fill-independent.edn)
