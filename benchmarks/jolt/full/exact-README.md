# Exact medium reference access

`RefAccess::visit` can cache complete per-key postings on immutable
reference columns. It uses the same caller-facing candidate callback. The
query still checks required columns and all remaining constraints.

The exact path accepts 33–4,096 distinct keys on columns between 1 Mi and
40 Mi rows. A cold use needs a sufficiently wide request and a sparse result
on a 1,024-row sample. It builds a bounded bitmap over the requested missing
keys, reads the mapped reference column sequentially, and publishes only
complete postings. Subsequent requests reuse those postings across queries,
restrict them to the requested row range, and emit the selected rows in
ascending order. Empty lists are cached too. No query identity or joined
result enters the cache. A narrow cold request, dense sample, oversized
posting set, or exhausted budget uses the existing zone or sequential scan
fallback.

Exact postings are charged by reserved vector capacity and a conservative
map-node allowance. Their 32 MiB subcap shares the existing 256 MiB directory
budget. Zone summaries and temporary allocations are outside that persistent
counter. The key bitmap is at most 512 KiB, and each build and selection
emits at most 262,144 postings. Whole-column build work is capped at eight
40 Mi-row column scans per open store, including partial rows from aborted
builds. The statistics also expose the separate sample count.

## Red/green count replay

Run from the branch root with the Jolt executable set explicitly.

```sh
python3 benchmarks/jolt/full/exact-probe.py --jolt /path/to/jolt \
  --baseline 77f44963833b3a1c8754dc23a274f268d6287c32
```

The script builds private C++17 FFI libraries and calls them in two Jolt
REPLs. With the baseline header, the helper visited 1,048,576 rows per
whole-column request to find six exact matches. The exact path visited
six, four for the smaller range, and two at the clipped boundary. It
preserved match order and excluded an occupied hash collision and an
unoccupied slot with a nonzero backing value. The empty range, duplicate
keys, dense fallback, exhausted-budget fallback and narrow cold fallback
also passed. The exact cache built once and charged 2,720 bytes in this
fixture.

## Selected full-snapshot observations

The original four public JOB queries were checked against the frozen oracle
on the 277,878,454-fact IMDb snapshot in actual Jolt v0.8.33 REPLs.
Retained medians exclude the first call to each query on the open handle.

| Query | Prior integrated build, ms | Candidate planner and exact access, ms | Exact cast candidates per retained query |
| --- | ---: | ---: | ---: |
| 17c | 199.113 | 78.562 | 12,500 |
| 31c | 199.851 | 44.698 | 24,930 |
| 26c | 310.091 | 32.774 | 52,355 |
| 17e | 255.584 | 308.723 | Did not use exact access |

The candidate built three cold batches, each scanning 36,244,344 mapped
reference rows, and charged 1,265,520 private bytes for the cached
postings. The three timed retained passes built nothing. A second candidate
library originally labeled pre-exact also contained the exact implementation.
The table compares cumulative engine changes and cannot attribute the
latency differences to exact access alone. Query 17e never entered the exact
path during this run. No whole-suite performance conclusion follows from
this selected sample.
