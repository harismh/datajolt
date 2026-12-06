(require '[clojure.edn :as edn]
         '[datalevin.core :as d]
         '[ldbc-snb-bench.queries.interactive :as ic])

(let [[db-path oracle-path output] *command-line-args*
      {:keys [parameters rows status] :as reference} (edn/read-string (slurp oracle-path))
      [left right] (mapv parameters [:person1-id :person2-id])]
  (assert (and (integer? left) (integer? right) (= :ok status) (vector? rows)) (pr-str (keys reference)))
  (with-open [conn (d/get-conn db-path)]
    (d/with-db conn
      (fn [db]
        (assert (= 18 (:revision db)))
        (assert (= 55076359 (d/count-datoms db nil nil nil)))
        (let [start (System/nanoTime)
              actual (vec (d/q (:query ic/ic14) db (:rules ic/ic14) left right))
              report {:id :ic14 :parameters parameters :revision (:revision db)
                      :rows actual :count (count actual) :expected-count (count rows)
                      :matched (= rows actual) :milliseconds (/ (- (System/nanoTime) start) 1e6)}]
          (spit output (str (pr-str report) "\n"))
          (assert (:matched report))
          (println "LDBC-SF1-EXTERNAL-WEIGHTED-OK" (:count report) (:milliseconds report)))))))
