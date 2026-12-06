# Native DSB SF1 source admission

Jolt Datalevin `7d92b2e7d79f70d8482a8054d7cde1cf066cc54d` called the original `datalevin-tpcds.runner/load-db` on the SF1 seed-42 DSB data kit `ec9a156ceee923db1114cbe388f6183b53d49787`. It parsed the original schema and all 480 SQL files natively, projected the 135 attributes needed by this workload and used public `d/fill-db` on each of the 24 raw tables. All 425 original SQL column descriptors, nullable and reference flags, entity bases, manifest values and typed first-eight-row samples matched the original JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. Tables with fewer than eight source rows contributed all their rows. [Raw schema and samples](raw-schema-samples.edn.gz) · [Portable check](raw-data.clj)

The load admitted 20,130,640 source rows in 602.09 s, including analysis. Process wall time was 606.69 s and peak RSS was 1,171,750,912 bytes on the shared host. A fresh native process reopened revision 24 with 139,693,211 facts. The original 24 per-table fact counts all matched. [Full loader times](raw-load.txt) · [Reopened table counts](raw-reopened.edn)

We compared independent filesystem clones of the finished raw store and the transactional native store built from the original JVM Datoms. All 6,528 columns matched in path, length and SHA-256, covering 1,185,245,036 bytes. The latter database used native Datalevin `f10c61d568ca665ce84422c924455a95bc80f5bc`. [Every column fingerprint](raw-column-sha256.json.gz) · [Original JVM-fed transactional construction](../jcch/TRANSACTIONAL.md)

Native query compiler `b37e15163b6198e45a2ecd7a98ad614e50351477` emits the original JVM Datalog forms for all 480 SQL instances. The full raw load at `7d92b2e7d79f70d8482a8054d7cde1cf066cc54d` used the same projected attributes for every instance. The original verifier ran on each independently raw-loaded database and produced 480 rows on each engine. The paired checker compared every returned value against the original JVM and the published SQL. Of the 480 rows, 244 contained at least one non-null minimum and 236 contained only nulls. [All actual native, JVM and published rows](raw-three-way.edn.gz) · [Separate raw original driver outputs](raw-original-answers.tar.gz)

Set the v0.8.33 Jolt project source paths to `src` and `benchmarks/tpcds-bench/src` in the source checkout being tested. Set `DATALEVIN_DLMDB_LIBRARY`, `DATALEVIN_JOLT_COLUMN_IMPORTER` and `DATALEVIN_JOLT_COLUMNS_LIBRARY` as in the [native column build](../jcch/TRANSACTIONAL.md). Run with a fresh database directory.

```sh
jolt run "$DSB_PARITY/raw-data.clj" "$SF1" "$OUT/schema.edn"
jolt run "$DSB_PARITY/raw-load.jolt" "$SF1" "$NEW_DB" 8192
jolt run "$DSB_PARITY/raw-reopen.clj" "$NEW_DB" "$DSB_PARITY/sf1-seed42-counts.edn" "$OUT/reopened.edn"
jolt run "$DSB_PARITY/raw-verify.clj" "$SF1" "$NEW_DB" "$SQL_ANSWERS" "$OUT/native.ednl" jolt "$JOLT_SHA"
```

For an original JVM capture, run the published `:load` alias from the pinned benchmark, then run the same `raw-verify.clj` in the original JVM project with arguments `"$SF1" "$JVM_DB" "$SQL_ANSWERS" "$OUT/jvm.ednl" jvm "$JVM_SHA"`. The separate [three-way checker](compare-raw.clj) compares each actual native and JVM row to the published SQL answer.


## Original verification process measurements

| Runtime | Raw load process s | Raw load peak RSS B | Full answer verifier process s | Verifier peak RSS B |
|---|---:|---:|---:|---:|
| Jolt load `7d92b2e7d79f70d8482a8054d7cde1cf066cc54d`, queries `b37e15163b6198e45a2ecd7a98ad614e50351477` | 606.69 | 1,171,750,912 | 187.33 | 926,302,208 |
| JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` | 293.78 | 2,416,082,944 | 818.07 | 2,616,377,344 |

Each verification process reopened its own store and compiled the 480 SQL inputs with its own implementation. Times include those steps, query execution, row capture, and comparison. They were measured on a shared host.

## Original warmup and measured passes

The two original `datalevin-tpcds.runner/bench` entry points each reopened the database from their own raw loader. With `:warmup 1` and `:runs 1`, each completed the entire 480-query stream once before measuring it a second time. The retained rows cover all 480 published identifiers in identical order. The separate three-way verification above captures the actual answer values. [Both full process logs and joined per-query timings](raw-default-passes.tar.gz)

| Runtime | Process wall seconds | Peak RSS bytes | Sum of 480 measured query durations, seconds |
|---|---:|---:|---:|
| Jolt `b37e15163b6198e45a2ecd7a98ad614e50351477` | 1,083.41 | 968,638,464 | 470.427488 |
| JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` | 670.60 | 6,905,430,016 | 38.577715 |

These correctness measurements shared the host. Process wall time includes startup, compilation and the untimed first pass. The measured sum uses each runtime's original query timer. Repeat in the native and original JVM project REPLs with their own absolute raw data and database paths.

```clojure
(require '[datalevin-tpcds.runner :as runner])
(runner/bench {:data-dir "/path/to/dsb-sf1" :db-dir "/path/to/own-db"
               :engine :datalevin :warmup 1 :runs 1})
```

Save each process output. Run `jolt run compare-passes.clj JOLT_LOG JVM_LOG SF1_ANSWERS OUTPUT_CSV` to verify every identifier and produce the paired query timings. [Timing check](compare-passes.clj)
