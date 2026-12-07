# DataScript write costs

This report separates input construction, database open, fill, and close. The paired stage probes use the same frozen 20,000-person input (`ee9e3e3a2cd560d8095991ae3b18b837b893454a6ec1019d33e289ef06fb7b11`, 1,800,052 bytes) and produce 100,000 exact EAV triples. Jolt source is `601803481316f33430ee5fb7cf2cafc2705ba26c`; the pinned JVM source is `fc56446e29e0384e4ce5e373c29b6c524c263255`. Both ran with in-memory KV and WAL disabled. The complete original benchmark medians and mode-level results remain in [TIMINGS.md](../../datascript/TIMINGS.md).

## Measured public stages

The original `datalevin-bench.datalevin/init` constructs its Datom vector before timing, then times `d/init-db` and closes afterward. This probe measures Datom construction separately, then measures open-only, fill-only, `init-db`, and close as distinct stages. Each fill starts with a newly opened empty database. Filled results are checked for all 100,000 triples before close.

| Stage | Jolt 60180348 | JVM fc56446e |
|---|---:|---:|
| Datom-vector build, three runs | 20.9–50.3 ms | 10.1–30.9 ms |
| Empty database open, warmed observations | 0.11–0.19 ms | 6.4–10.6 ms (one cold open: 92.9 ms) |
| Fill only, warmed observations | 2,427–2,567 ms | 91.8–115.1 ms (one cold fill: 331.3 ms) |
| `init-db` total, three runs | 2,664–3,437 ms | 93.3–98.4 ms |
| Close after fill/init | 0.22–0.37 ms | 0.33–1.37 ms |

Exact per-run observations are preserved in [Jolt stage EDN](write-jolt-stage.edn) and [JVM stage EDN](write-jvm-stage.edn). A separate process ran the Jolt stage probe in 45.51 seconds wall time, 42.60 seconds user time, and 587,874,304 bytes maximum RSS. Its measured peak footprint was 616,875,040 bytes. The JVM process took 21.28 seconds wall time, 40.90 seconds user time, and 806,420,480 bytes maximum RSS (peak footprint 849,905,272 bytes). These process totals include runtime startup, fixture read, assertions, and all probe stages; they are not stage timings.

## Inner fill profile

To identify work inside the public Jolt fill, I copied the exact frozen `src/datalevin/core.jolt` blob into a private scratch project and verified its pre-instrumentation SHA-256 as `c430b14ea7581feb6e2cf1c42a2622b7c564975d661c41d3dc6122476b5608cb`. The scratch-only patch in [write-apply-profile.patch](write-apply-profile.patch) adds one aggregate timer and counters immediately around the existing `tx/apply-tx` call in `write-materialized-forms!`. It does not time individual Datoms or alter the repository source. The public `d/init-db` path and same 100,000-datom input were used.

That run applied 100,000 forms in 26 calls (the first empty initialization pass plus 25 batches at the existing 4,096 batch size). Cumulative time inside `tx/apply-tx` was 328.267 ms. The whole instrumented init took 2,540.991 ms and returned 100,000 triples. The profile is [write-jolt-apply-profile.edn](write-jolt-apply-profile.edn); the exact scratch source delta is attached so the probe can be reconstructed without changing production code. The measured apply phase accounts for only part of fill time; the rest includes EDN staging/replay, LMDB transaction work, index maintenance, and snapshots. The available profile does not isolate those costs further.

## Add-one semantics

The original benchmark's `add-1` performs five separate `d/db-with` calls for each person, using the same string `:db/id` each time. Each string is a fresh tempid in each independent transaction. On the frozen fixture this makes 100,000 one-fact entities, whereas `init-db` makes 20,000 entities with five facts each. The two relations have the same attribute/value multiset but different EAV triples; the helper asserts this distinction. Therefore the official add-1 medians (Jolt 1,590.1 ms; JVM 1,576 ms) are not a like-for-like cost for adding the same 100,000 triples as init.

As a semantic control, the helper also repeats the same 100,000 public `d/db-with` calls with each string ID parsed to its positive numeric EID. This preserves 20,000 entities and matches the exact 100,000 triples from init. It measured 1,409.9 ms on Jolt and 1,487.6 ms on the JVM in the recorded runs. This is a diagnostic variant, not a replacement for the original benchmark mode.

## Reproduction

`write-probe.clj` contains the shared input preparation and public-call stage runner. The previously captured Jolt and JVM reports were run in separate source-pinned projects, with the input loaded and Datoms constructed before each timed fill. The scratch apply profile was run with Jolt v0.8.33 and this form around the public init call:

```clojure
(let [profile (atom {:calls 0 :elapsed-ns 0 :forms 0})]
  (binding [datalevin.core/*write-profile* profile]
    (datalevin.core/init-db datoms nil schema opts)))
```

The dynamic counter exists only in the patched private scratch copy. The checked-in patch documents the insertion point; remove the instrumentation after replay to restore the exact frozen blob.
