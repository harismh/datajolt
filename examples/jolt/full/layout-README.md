# Mixed-width immutable column layout

New imports write catalog version `DTLV-JOLT-BULK-MIXED-LE-V2`. Its header is
`<magic>\t<fact-count>`. Each column line is
`<attribute>\t<type>\t<value-width>\t<lo>\t<hi>\t<count>`. Value files and
presence bitmaps remain separate: `.v` stores packed little-endian values;
`.b` stores one presence bit per entity in the inclusive `lo..hi` domain.

String offsets (`s`) and positive reference IDs (`r`) choose their width
independently. They use unsigned 32-bit cells when their maximum is at most
`UINT32_MAX`, otherwise unsigned 64-bit cells. Long values (`l`) always use
signed two's-complement 64-bit cells so `INT64_MIN` through `INT64_MAX` remain
representable. The importer rejects offset overflow and invalid cell widths.
`--force-wide` is available for isolated fallback checks. The reader still
accepts the original `DTLV-JOLT-BULK-LE64-V1` header and its five-field catalog
rows, mapping those values to 64-bit cells.

Run the independent C++ boundary/mapping checks, tiny normal and forced-wide
imports, corrupt-width rejection, and real Jolt REPL query checks with:

```sh
DATALEVIN_DLMDB_LIBRARY=/path/to/libdlmdb.dylib \
JOLT=/path/to/jolt \
python3 examples/jolt/full/test_layout.py
```

The test uses only a 10-record synthetic stream. It checks string and narrow
reference width 4, reference width 8 above `UINT32_MAX`, signed extrema,
sparse presence, forced width 8, and rejection of width 3 without scanning any
full-corpus input.
