# STATS-CEB query parity on 24 rows

Embedded Jolt `84982b35` and upstream JVM Datalevin `fc56446e` returned identical entity tuples for all 146 STATS-CEB query bindings. The upstream translator produced 58 distinct join shapes. Both REPLs returned `{:bindings 146, :nonempty 91, :rows 440}`. We also verified the JVM's internal `count-plan*` against every public relation. [Fixture tables](tables.json) · [Frozen JVM relations by binding](jvm-relations.edn) · [Upstream verification code](../../../../benchmarks/stats-ceb/src/datalevin_stats_ceb/verify.clj)

The fixture has three synthetic rows in each of eight tables, 123 datoms and repeated foreign keys. The original translator generates the Datalog forms, entity IDs and timestamps directly from the benchmark's pinned SQL and these tables. The public check transacts the fixture and materializes each relation. A separate full-data run uses Jolt `26048467677f` and its immutable bulk loader and count-only executor against JVM Datalevin `fc56446e29e0`. [Full-data counts, time and memory](full/README.md) · [Upstream workload and published results](../../../../benchmarks/stats-ceb/README.md)

In Jolt v0.8.33 the upstream loader's three-argument `create-conn` raised a wrong-arity error, and `datalevin.core/datom` and `datalevin.core/fill-db` were unavailable. Requiring the upstream `datalevin.query.execute` count namespace failed during macroexpansion in `datalevin/util.clj`. These are separate from the public `d/q` read results above. [Shared REPL probe](probe.clj)

## Replay

From the repository root, generate the fixture from the exact SQL used by the upstream verifier. The generator checks the SQL digest before invoking the original `prepare.py`.

```sh
export STATS_PARITY_DATA="$(mktemp -d)"
export STATS_PARITY_DIR="$PWD/examples/jolt/parity/stats"
curl -fLsS -o "$STATS_PARITY_DATA/stats_CEB.sql" \
  https://raw.githubusercontent.com/Nathaniel-Han/End-to-End-CardEst-Benchmark/670cb8d4bf4cbfa32f94fdf17f33973d3fd67d1b/workloads/stats_CEB/stats_CEB.sql
python3 "$STATS_PARITY_DIR/prepare_fixture.py" \
  "$STATS_PARITY_DATA/stats_CEB.sql" "$STATS_PARITY_DATA/fixture.edn"
```

Load the shared probe in a Jolt REPL started in `examples/jolt` with `DATALEVIN_DLMDB_LIBRARY` set. Load the same probe in a JVM REPL started from the prepared upstream checkout. Each invocation creates a fresh database.

```clojure
(def base (System/getenv "STATS_PARITY_DATA"))
(def probe (System/getenv "STATS_PARITY_DIR"))
(load-file (str probe "/probe.clj"))

;; Jolt
(stats-parity/check! (str base "/fixture.edn") (str base "/jolt-db")
                     (str probe "/jvm-relations.edn") nil)

;; JVM
(require '[datalevin.query.cache :as cache] '[datalevin.query.execute :as execute])
(stats-parity/check! (str base "/fixture.edn") (str base "/jvm-db")
                     (str probe "/jvm-relations.edn")
                     (fn [query db] (execute/count-plan* (cache/parsed-q query) [db])))
```
