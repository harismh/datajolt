# Mapped posting validation in JOB

JOLT-125 measures the cost of reopening prepared reference directories. The baseline validation format checks each selected tile's 4,097 offsets and all of its row IDs before a lookup. The page format retains the same tile and payload layout and verifies only the selected 64-bucket offset slices and the selected 4 KiB posting pages. All selected pages across the search are checked before a callback can emit rows. A damaged selected page falls back to the packed scan.

The on-disk format remains tied to the database environment, read transaction and column group, or the immutable source file identities. The new writer uses a separate `.rdi2` suffix. The reader first tries a matching `.rdi2` and then a legacy `.rdi`. It preserves existing `.rdi` files. Prepare into a new directory to compare the new format with an existing legacy directory.

## Reproduction

Build the baseline and candidate transactional libraries with [the transactional build script](../../../../examples/jolt/parity/transactional-job/build.sh). Use the original JOB snapshot and saved JVM answers at `fc56446e29e0384e4ce5e373c29b6c524c263255`. Put the unchanged prepared `.zone` files in separate empty candidate and control directories. Point `DATALEVIN_JOLT_REF_INDEX_DIR` at one directory and use the [frozen JOB replay](../2026-12-07-jolt-spill/README.md) with `DATALEVIN_JOLT_REF_INDEX_TRACE=1`. Run each build on the same original 113 forms in a new Jolt REPL to prepare its reference directory. This produces six reference files with matching stems per build. Compare reopened execution in new Jolt processes at 32 MiB and 1 MiB, with the original query order and its reversal. Keep preparation out of those measurements.

For legacy counters, run `patch ref_access.hpp < /path/to/instrument-v1.patch` in the disposable baseline source directory. Each `RDI-FIRST` row contains offset bytes, row bytes, offset-hash nanoseconds, row-hash nanoseconds and structural-check nanoseconds. `RDI-REPEAT` marks an already checked tile. For page counters, run `python3 instrument-v2.py /path/to/disposable/examples/jolt/full` before compiling the candidate diagnostic library. Each `RDI-PAGES` row reports first checks, bytes, nanoseconds and cached checks for offsets, followed by the four equivalent posting-row values. Use the ordinary production library for timing.

For an independent sparse, skewed and dense layout, generate the three-million-row fixture from the [scan experiment](../2026-12-07-job-scan-experiments/README.md). Use the candidate `examples/jolt/full/prepare-ref-index` to prepare its sidecars. Run its held-out probe against that directory, then copy the directory and run `python3 damage-posting-page.py /path/to/copied-index`. The damage script changes one selected posting word in the latest tile with the chosen key and leaves the stored hash intact. Open a new Jolt REPL and rerun the held-out probe with the copied sidecars. The diagnostic library reports `RDI-FALLBACK` and the original oracle checks still apply. The native `test_ref_index.cpp` fixture also directly checks zero partial emissions with a corrupt final tile, concurrent cold verification, legacy reads and unchanged snapshot identity rules.

## Operator observations

The baseline original-order diagnostic reopened the prepared JOB payload and used one read scope for an initial pass and two retained passes. All three passes returned the exact 113 JVM relations. Cold verification touched 1,277 tiles. It read 20,927,476 offset bytes in 21.64 ms, hashed 166,842,436 posting-row bytes in 373.67 ms, and spent 52.63 ms in structural checks. The passes also made 28,484 cached tile checks.

The page-format diagnostic used the same three query passes. Cold verification covered 25,674 offset slices (6,675,240 bytes, 61.88 ms) and 21,560 posting pages (88,305,120 bytes, 367.14 ms), including structural checks. The repeat passes validated no new data and recorded 70,320 cached offset checks and 72,191 cached row checks each. It read about half the validation bytes, with a smaller reduction in instrumented validation time.

Six old posting files occupied 187,930,680 bytes. Six new posting files occupied 188,901,960 bytes, an increase of 971,280 bytes (0.52%). These totals exclude the unchanged zone summaries.

The independent three-million-row store returned 128 exact relations across the two caps and intact and damaged copies. The damaged copy triggered 16 fallbacks per cap. The intact copy triggered none.

Two exploratory production rounds on the same held-out snapshot checked 256 exact answers. At 1 MiB the skewed groups took 62.59 and 63.50 ms with legacy validation and 48.32 and 48.14 ms with page validation. The dense control spent 272.77 and 274.24 ms with the legacy build and 328.18 and 334.19 ms with the page build, and exercised no page validation. These short passes ran while other work shared the host.

Separate serialized production preparation passes each generated six posting files from the original 113 queries. The legacy process took 6.61 s wall time and 442.69 MiB peak charged memory. The page-format process took 8.38 s and 446.17 MiB. An earlier page-format process took 6.20 s in query work, compared with 7.49 s in the serialized repeat. These timings include query execution alongside construction and are sensitive to file-cache state.
