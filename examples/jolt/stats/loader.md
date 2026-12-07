# Import prepared STATS into Jolt V2 columns

Use the output directory from the original STATS translator. The importer needs
`tables.json` and the eight named TSVs. It uses the manifest's field order and
allows known optional fields to be omitted. A blank field yields no datom. Zero
is a present value.

```sh
c++ -std=c++17 -O3 examples/jolt/full/import.cpp -o /tmp/dtlv-v2-import
python3 examples/jolt/stats/import.py PREPARED_DIR NEW_SNAPSHOT --converter /tmp/dtlv-v2-import
```

The destination parent must exist, and the destination must be fresh. The
importer streams rows into the generic native converter's big-endian EAV wire
format. The converter makes two passes over a file-backed mapping, uses
file-backed output columns, and rejects duplicate cardinality-one facts,
including duplicate Id witnesses. The importer checks the exact Id-derived
entity domain, signed 64-bit scalar values, and the encoded table domain for
each reference. A reference can point to an absent row. It verifies the
manifest's row counts and the native catalog's per-column and total fact
counts, then prints a JSON receipt with per-table totals.

Python memory is bounded by the schema, the capped manifest and the current
record. The destination filesystem must have space for the temporary wire
stream and the output columns. Native V2 allocates each value mapping and
presence bitmap over that attribute's observed entity span. A wide spread
within one table can therefore consume more file address space than an equally
sized dense table, regardless of the table's absolute EIDs.

All work happens inside a private sibling staging directory. A same-filesystem
rename publishes the validated native directory in one operation. macOS and
Linux use a no-replace rename, so competing imports cannot overwrite the
winner. Normal failures clean the staging directory. Process termination can
leave a private `.stats-import-*` directory, which does not prevent retrying.

## Verification

Set `DATALEVIN_JOLT_COLUMNS_LIBRARY` to a V2 reader library and
`DATALEVIN_DLMDB_LIBRARY` to the built DLMDB library, then run:

```sh
python3 examples/jolt/stats/test_import.py /tmp/dtlv-v2-import /path/to/jolt
```

The following checks used Jolt `26048467677f1a92821d3dff8c06b78f57db9d57` and data prepared by JVM upstream source `fc56446e29e0384e4ce5e373c29b6c524c263255` (the upstream translator is Python). The bounded test checks repeated public opens in a real Jolt REPL, the raw
column values and presence bits, malformed input cleanup, and competing
publication. Importing the prepared 24-row differential fixture produced 123
facts. Importing the eight original prepared tables produced 1,029,842 rows
and 4,945,922 facts. Wide-entity query execution has a separate test and
implementation path from storage compatibility.
