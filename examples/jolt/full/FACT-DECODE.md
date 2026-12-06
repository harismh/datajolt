# Canonical fact stream decoder

`full.fact-decode` decodes the canonical `facts.bin` wire stream used by the
bulk importer. From `examples/jolt`, load it directly with
`(require '[full.fact-decode :as facts])`. `decode-one` reads one record at a
byte offset and takes kind `"s"` for a UTF-8 string, `"r"` for a reference, or
`"l"` for a signed 64-bit value. `decode-stream` takes a byte array and a
vector indexed by attribute ID; it only needs to cover IDs present in the
stream (the current schema has 81 attributes).

The stream is always big-endian: entity is BE64, attribute is U8, strings are
BE32 byte length plus bytes, and numeric/reference values are BE64. In
contrast, the current C++ bulk importer writes numeric values in native
little-endian mapped `.v` files on supported hosts. Those files are not
canonical stream records and must not be decoded with the BE64 wire reader.
The importer validates entity IDs as positive signed 64-bit values, references
as positive IDs, and record bounds. String bytes are copied verbatim by C++;
Jolt's `String` conversion replaces malformed UTF-8 with U+FFFD. Valid UTF-8
records decode identically.

Run the independent edge checks and optional 128-record genuine fixture with:

```sh
JOLT=/path/to/jolt \
JOLT_FACT_FIXTURE=/path/to/facts.bin \
examples/jolt/full/check-fact-decode
```

The optional fixture is exactly the first 128 genuine canonical records
(3,285 bytes). To create one from an exported stream, use
`head -c 3285 original-facts.bin > prefix.bin`. The test checks its size before
reading it, so it cannot accidentally load the full multi-gigabyte export.

The command exercises normal REPL/JIT loading and builds/runs an optimized
self-contained executable from an isolated source root. The build reports the
number of compiled native regions; this decoder uses one static native scalar
BE-byte reader while bounds checks, UTF-8 conversion, and record assembly stay
managed. No full-corpus scan or database import is performed.
