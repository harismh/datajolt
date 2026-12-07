(require '[clojure.edn :as edn] '[datalevin-tpcds.data :as data])
(let [[root out oracle] *command-line-args*
      w (data/read-workload root)
      sample (fn [[table columns]]
               [table (data/with-rows w table
                        (fn [rows]
                          (mapv (fn [row] (mapv data/parse-field columns (vec row)))
                                (take 8 rows))))])
      observations {:bases (:bases w) :tables (:tables w) :manifest (:manifest w)
                    :typed-samples (into (sorted-map) (map sample) (:tables w))}
      table-count (count (:tables w))
      column-count (reduce + (map count (vals (:tables w))))]
  (assert (= 24 table-count))
  (assert (= 425 column-count))
  (when oracle (assert (= observations (edn/read-string (slurp oracle)))))
  (spit out (pr-str observations))
  (println "DSB-RAW-DEFINITIONS" table-count column-count))
