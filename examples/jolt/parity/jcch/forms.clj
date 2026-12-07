(require '[clojure.java.io :as io]
         '[datalevin-tpch.common :as c]
         '[datalevin-tpch.queries :as q])

(let [[normal skew out sql-out] *command-line-args*
      streams (mapv (fn [[mode dir]] [mode (c/workload {:workload :jcch :data-dir dir})])
                    [[:normal normal] [:skew skew]])
      cases (vec
              (for [[mode workload] streams
                    :let [forms (q/workload-queries workload)]
                    id (q/query-ids)]
                {:mode mode :id id :query (forms id)
                 :order (q/ordering id) :limit (q/limit id)}))]
  (assert (= 44 (count cases)))
  (spit out (pr-str cases))
  (when sql-out
    (let [sql (vec (for [[mode workload] streams, dialect [:sqlite :postgres], id (q/query-ids)]
                     [mode dialect id (c/query-sql workload dialect id)]))]
      (assert (= 88 (count sql)))
      (spit sql-out (pr-str sql))))
  (println "JCC-H-MANIFEST-OK" (count cases)))
