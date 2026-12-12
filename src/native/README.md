# Native column executor

This directory serves the Jolt runtime and the importer compatibility tests.
The [jank implementation](../../examples/jank/README.md) has its own
[column importer](../datajolt/columns.jank), [reference indexes](../datajolt/column_source.jank)
and [query engine](../datajolt/query.jank). Its build only needs the C storage library and zlib.

Jolt's `datalevin.jolt.columns` namespace calls this C++ library for indexed scans, joins, counts, and aggregates. The default build reads immutable column directories. The transactional build also reads columns from a DLMDB transaction.

From the repository root, choose the build for the store you want to open. Each command prints the shared library path and builds the bulk importer beside it.

```sh
src/native/build /tmp/datajolt-columns

# Set DLMDB_INCLUDE_DIR to the directory containing dlmdb.h and
# DATALEVIN_DLMDB_LIBRARY to the absolute path of the DLMDB shared library.
src/native/build --transactional /tmp/datajolt-transactional
```

Set `DATALEVIN_JOLT_COLUMNS_LIBRARY` to the printed path before starting Jolt. To bulk-load a transactional store, also set `DATALEVIN_JOLT_COLUMN_IMPORTER` to the `import` executable in the same output directory. The [sales example](../../examples/jolt/README.md) shows how to start a REPL. The [transactional JOB guide](../../benchmarks/jolt/parity/transactional-job/README.md) exercises the indexed path.

Run the native regression suites from the repository root with Jolt on your path and `DATALEVIN_DLMDB_LIBRARY` set.

```sh
python3 test/native/test_bulk.py
python3 test/native/test_layout.py
```
