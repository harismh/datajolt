(require '[clojure.edn :as edn] '[clojure.java.io :as io] '[datalevin.core :as d])
(let [[dir reference output] *command-line-args*
      expected (update-vals (edn/read-string (slurp reference)) :facts)]
  (assert (.isFile (io/file dir "data.mdb")))
  (with-open [conn (d/get-conn dir)]
    (d/with-db conn
      (fn [db]
        (let [counts (reduce (fn [summary attr]
                               (update summary (namespace attr) (fnil + 0)
                                       (d/count-datoms db nil attr nil)))
                             (sorted-map) (keys (d/schema conn)))
              facts (d/count-datoms db nil nil nil)]
          (assert (= expected counts))
          (assert (= 24 (:revision db) (count counts)))
          (assert (= 139693211 facts (reduce + (vals counts))))
          (spit output (pr-str {:revision (:revision db) :facts facts :table-counts counts}))
          (println "DSB-REOPENED-ORIGINAL-TABLES" (count counts) facts))))))
