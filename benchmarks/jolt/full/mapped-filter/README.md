# Mapped cast candidate filter

Run from the repository root with the Jolt executable set explicitly. This probe reads the original 64-bit IMDb snapshot with catalog version `DTLV-JOLT-BULK-LE64-V1`.

```sh
JOLT=/path/to/jolt benchmarks/jolt/full/mapped-filter/run \
  /path/to/imdb-columns-final 12654303 32768
```

The script builds the C++ executable and FFI library in one scratch directory,
then removes it. It opens the immutable store read-only and maps only the
columns it uses. The given offset is relative to the intersection of the
`:cast-info/nr-order` and `:cast-info/role` column extents. It selects a bounded
slice across this fixture's actor/actress boundary. The bitmap selects the
IMDb `actor` role resolved through the mapped `:role-type/role` column. A row
survives when both facts are present, the role belongs to that domain, and
its billing order is at most 5.

Both C++ lanes run the same filter using the production column presence and
value representations. The Jolt region runs the same predicate over typed
managed copies of the bounded value slices. Occupancy may be misaligned at
the slice start, so each column also supplies its own bit offset. Read-only
FFI pointers borrow the C++ handle only within its synchronous lifetime. The
result pointer is an output owned by the same handle. Only managed arrays
and result values survive closure.

The check compares every returned ID with a separate managed reference in
encounter order. It also tests an empty batch, rejected bridge bounds, a
permuted synthetic batch with missing values and out-of-range IDs, bitmap
bits 63 and 127, untouched output past the result prefix, and reuse of
managed copies after the mapping closes. On Jolt v0.8.33, the native region
rejects `^longs` arguments containing values outside the fixnum range. The
benchmark transfers the arbitrary 64-bit bitmap as raw bytes instead, with
no unpacking step. The mapped value and ID arrays fit the current native
entry contract in this slice. A general signed-64-bit migration would need
additional representation or fallback work.

## Matched Jolt compiler control

The runner now alternates the ordinary hinted Jolt loop and a static native
region generated from the same body. It also records an explicit transfer-only
lane. [Paired REPL results, raw samples and production FFI evidence](../../../JOB-bench/results/2026-12-07-query-performance/compiler/README.md)

## Earlier mapped-access comparison on macOS arm64 with Jolt v0.8.33

The region reported `:jit`. Each sample ran eight passes over 32,768
candidates. Five post-warmup samples per lane gave these medians.

| Lane | Median ms per sample | Transfer per pass |
| --- | ---: | --- |
| C++ direct | 0.459 | No copy |
| C++ batch called through Jolt FFI | 0.418 | Count only |
| C++ batch with result returned into a managed array | 0.478 | 24,912 output bytes |
| Jolt native region with preloaded managed arrays | 1.353 | No timed copy |
| Jolt native region with a full copy round trip | 3.517 | 794,633 input bytes and 24,912 output bytes |

All lanes retained 3,114 IDs per pass, with checksum `350833736452`.
The C++ filter visited 32,768 candidate IDs, checked billing presence
32,768 times and role presence 15,896 times, read 15,896 role values and
bitmap words, and read 7,856 billing values. The transfer timer copies the
entire bounded input slice on every pass. It includes both occupancy
bitmaps, candidate IDs, role and billing arrays, the domain word bytes,
and the retained-ID prefix back to the foreign result buffer. The 56-byte
layout header, allocation, store open, map creation, and role-domain
construction are one-time setup outside both timed paths.

The round-trip median was about 8.4× the existing C++ batch through FFI.
Even the preloaded Jolt kernel was slower. Keep the C++ filter. These
results cover one warm mapped slice and do not measure query planning,
cold I/O, or whole-query latency.
