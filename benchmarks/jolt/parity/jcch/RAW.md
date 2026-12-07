# Original SF1 raw table load in native Datalevin

Jolt Datalevin `bb8e7cc580ae8b82313cf9a345ae232be3c94942` ran the original `datalevin-tpch.datalevin/db` on the eight generated, skewed SF1 `.tbl` files. It computed the original entity layout, called each original row-to-Datom constructor, committed one public `d/fill-db` per table and analyzed the current database after the final commit. The input had 8,660,030 rows. In a fresh native process the resulting revision was 8, the count was 123,370,115 facts, and the per-table counts matched original JVM `fc56446e29e0384e4ce5e373c29b6c524c263255`. [Complete load log](raw-load.log) · [Fresh public reopen](raw-reopened.edn)

We compared the raw-loaded native database against the native transactional database built at `f10c61d568ca665ce84422c924455a95bc80f5bc` from Datoms exported by that original JVM. All 1,024 column keys matched in name, byte length and SHA-256. The 1,952,989,049 matched payload bytes include each table’s occupancy, typed column values and UTF-8/tuple payload. Both readers used read-only transactions on the closed inputs. [Per-key fingerprints](raw-column-sha256.json.gz) · [Reference construction](TRANSACTIONAL.md)

| Native source | Input rows | Reopened facts | Load wall | Analysis | Whole process | Peak RSS |
|---|---:|---:|---:|---:|---:|---:|
| Jolt `bb8e7cc580ae8b82313cf9a345ae232be3c94942` | 8,660,030 | 123,370,115 | 1,353.89 s | 0.10 s | 1,357.74 s | 1,510,916,096 B |

These are correctness-run measurements from a shared host. The row-layout scan and native conversion are included. All six million lineitems took 862.13 s in the original table admission. [Per-table times](raw-load.log)

Use Jolt v0.8.33 with `src`, `benchmarks/tpch-bench/src` and `benchmarks/host-control/src` on its source path. Set `DATALEVIN_DLMDB_LIBRARY`, `DATALEVIN_JOLT_COLUMN_IMPORTER` and `DATALEVIN_JOLT_COLUMNS_LIBRARY` as in the [transactional build instructions](TRANSACTIONAL.md). From that Jolt project:

```sh
jolt run "$JOLT_TREE/benchmarks/jolt/parity/jcch/raw-load.jolt" "$SF1_SKEW_TABLES" "$NEW_DB" 8192
jolt run "$JOLT_TREE/benchmarks/jolt/parity/jcch/raw-reopen.jolt" "$NEW_DB" \
  "$JOLT_TREE/benchmarks/jolt/parity/jcch/sf1-seed42.edn" "$OUT/reopened.edn"
python3 "$JOLT_TREE/benchmarks/jolt/parity/jcch/compare-columns.py" \
  --library "$DATALEVIN_DLMDB_LIBRARY" --jvm-fed "$JVM_FED_NATIVE_DB" \
  --native-raw "$NEW_DB" --output "$OUT/column-sha256.json"
```
