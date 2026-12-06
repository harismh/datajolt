(require '[clojure.java.io :as io]
         '[datalevin-tpch.common :as c]
         '[datalevin-tpch.queries :as q])

(let [[normal skew out] *command-line-args*
      cases (vec
              (for [[mode dir] [[:normal normal] [:skew skew]]
                    :let [workload (c/workload {:workload :jcch :data-dir dir})
                          forms (q/workload-queries workload)]
                    id (q/query-ids)]
                {:mode mode :id id :query (forms id)
                 :order (q/ordering id) :limit (q/limit id)}))]
  (assert (= 44 (count cases)))
  (spit out (pr-str cases))
  (println "JCC-H-MANIFEST-OK" (count cases)))
