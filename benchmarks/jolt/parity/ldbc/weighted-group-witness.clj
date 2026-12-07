(require '[clojure.edn :as edn]
         '[datalevin.jolt.aggregate :as aggregate]
         '[datalevin.jolt.query.jvm-group-order :as jvm-order]
         '[datalevin.parser :as p])

(let [[path] *command-line-args*
      query '[:find ?a ?b (count-distinct ?v) :where [?a :fixture/key ?b] [?a :fixture/value ?v]]
      columns (p/find-elements (:qfind (p/parse-query query)))
      {:keys [finish-ordered]} (aggregate/prepare columns nil)
      cases (edn/read-string (slurp path))
      unsupported {[:noninteger 1] [0] [2 3] [1]}]
  (assert (= 30 (count cases)))
  (doseq [{:keys [tuples expected mode]} cases]
    (assert (= expected (finish-ordered tuples)) (str "Ordering mismatch " mode " for " (count tuples) " groups")))
  (assert (identical? unsupported (jvm-order/entries unsupported (keys unsupported))))
  (println "NATIVE-JVM-GROUP-ORDER-VERIFIED" (count cases)))
