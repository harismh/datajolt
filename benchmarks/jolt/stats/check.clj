(require '[clojure.edn :as edn]
         '[datalevin.core :as d]
         '[datalevin.jolt.columns :as columns])

(defn verify-counts! [snapshot manifest fixture-oracle]
  (let [queries (edn/read-string (slurp manifest))
        expected-rows (when fixture-oracle (edn/read-string (slurp fixture-oracle)))
        counts (if expected-rows
                 (mapv (fn [[id rows]] [id (count rows)]) expected-rows)
                 (mapv (fn [[id _ answer]] [id answer]) queries))]
    (assert (= (vec (range 1 147)) (mapv first queries) (mapv first counts)))
    (with-open [db (columns/open-db snapshot)]
      (mapv (fn [[id query _] [_ expected]]
              (let [actual (d/count-query query db)]
                (when-not (= expected actual)
                  (throw (ex-info "STATS count differs" {:binding id :actual actual :expected expected})))
                [id actual]))
            queries counts))))

(defn check! []
  (let [result (verify-counts! (System/getenv "STATS_SNAPSHOT") (System/getenv "STATS_QUERIES")
                               (System/getenv "STATS_FIXTURE_ORACLE"))]
    (prn {:jolt (System/getenv "STATS_JOLT_SHA") :jvm (System/getenv "STATS_JVM_SHA")
          :verified (count result) :nonempty (count (filter (fn [[_ n]] (pos? n)) result))
          :sum (reduce + (map second result)) :counts result})
    (println "STATS-COUNT-CHECK-PASSED")))
