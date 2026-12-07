# Original DataScript benchmark reads and rules

The original 20,000-person seed-42 input and the original wide graph
generator ran in persistent REPLs at native
`601803481316f33430ee5fb7cf2cafc2705ba26c` and JVM
`fc56446e29e0384e4ce5e373c29b6c524c263255`. The two engines produced
byte-identical sorted tuples for all eight original and diagnostic
cases. The answer stream and source fixture hashes are in the
provenance receipt. The separately published benchmark timed the
original entry point and duration-controlled repeats.
[Original timing entry point](../../datascript/TIMINGS.md) · [Provenance](read-provenance.edn)

| Same resident database and public query, ms | Native first | Native repeat median | JVM first | JVM repeat median |
| --- | ---: | ---: | ---: | ---: |
| qpred1, literal 50,000 | 65.019 | 51.117 | 83.120 | 7.028 |
| qpred2, input 50,000 | 53.740 | 52.372 | 8.375 | 4.539 |
| qpred2, input 75,000 | 57.637 | 62.153 | 16.667 | 2.219 |
| q5 | 2,569.307 | 2,729.276 | 486.354 | 306.155 |
| q5, deduplicated age input | 107.251 | 97.047 | 54.349 | 33.320 |
| wide-7x3 | 409.639 | 416.221 | 148.533 | 36.979 |
| wide-7x3, source 1 | 13.050 | 13.226 | 18.409 | 1.391 |

The first timings measure the first call to that case in this
session. Later cases can inherit JIT and parser warming. Repeats use
the same resident data and public query form. The JVM has result
caching disabled through the original `datalevin.query/*cache?*`
binding. Parser, planner and backing-store caches retain their default
lifecycles. The native public call still compiles the query. A separate
instrumented prepare measured 0.065–0.160 ms in the salary cases, and
the operator counters show that the scan and predicates still execute.
Loading, tuple sorting, explain and diagnostic instrumentation are
outside the timing samples. The whole-process resource totals in the
provenance receipt include those other stages.

## Salary range

Jolt's ordinary evaluator issued one full salary probe and ran the
predicate on all 20,000 tuples for both the literal and input forms.
Raising only the input to 75,000 changed the output from 9,997 to
5,063 rows while still visiting all 20,000 salaries. The original
JVM plan initializes from an open salary range and produced exactly
9,997 or 5,063 tuples at that step, with no late predicate. The JVM's
outer explain flag for the adaptive access alternative is false
even though its conventional plan selects the bounded range.
On a separately loaded copy, changing just entity 7,271's salary
from 3 to 100,000 added exactly one row. The independently retained
unmodified database still returned the original 9,997 rows. The
first trial shared storage between the original JVM `db-with`
arguments and changed the earlier handle's result, so the final
control uses separate databases for that comparison.

## q5 witness expansion

The seeded input contains 2,499 Ivan records with 100 distinct ages.
Those ages cover all 20,000 people. Jolt's actual joins used one
indexed name probe, 2,499 entity-age probes and 2,499 age-value probes.
The age-value probes produced 502,137 witness rows. The evaluator
then issued 502,137 last-name probes before distinct projection
returned 20,000 tuples. These are logical lookup and tuple counts
on the resident input.

The equivalent query supplied the exact deduplicated set of Ivan ages as
one collection input and returned the same tuples. It issued 100
age-value probes and 20,000 last-name probes. The timings for this
control exclude extracting the set from the supplied people fixture.
The JVM explain selected a pre-materialized value-lookup plan for
the original `q5`. The observed explain attributed 197.403 ms to
planning and 141.053 ms to execution. These are the explain run's
stage timings. Its materialization stages also estimate 502,137
logical witness probes for the last-name join. Their reported lookup
counts belong to the selected plan's cost model.

## Wide closure

The actual wide graph contains 3,279 edges and 4,362 distinct
endpoints. A single Jolt base probe returned all 3,279 edges.
The full closure emitted 9,886 unique rows. Its instrumented
closure took 408.284 ms, with 4.416 ms in matrix result collection.
The full native code iterates a 4,362-by-4,362 BitSet closure domain.
The original JVM explain keeps the rule in its late clauses, and
the runtime hook observed the specialized full-transitive EAV
operator at 32.891 ms. Binding only source 1 produced four rows
on both engines. Native still loaded all edges for that bound
control, then evaluated a bound goal instead of the full matrix.

[Native probes and stage times](read-native.ednl) · [Original JVM plans](read-jvm.ednl)

## Replay

Run `read-replay.py` with the Jolt worktree, fresh output directory,
pinned original JVM checkout, Jolt executable, DLMDB library, cached
JVM classpath file and original `people20k.edn`. The script archives
the pinned native source, extracts the original query forms and graph
constructor, and checks byte equality of the fully sorted answers.
