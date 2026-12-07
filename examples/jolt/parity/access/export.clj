(require '[access-path-bench.core] '[datalevin.core :as d] '[clojure.java.io :as io])

(defn original [sym]
  (deref (ns-resolve 'access-path-bench.core sym)))

(let [[records top root] *command-line-args*
      records (parse-long records)
      opts {:records records :source-top (parse-long top) :limit 10 :dimensions 16
            :keep-every 10 :fanout 64 :batch-size 500 :seed 42
            :workloads #{:ave :idoc :control :fulltext :vector}
            :tags (mapv #(str "tag-" %) (range 64))}
      random (java.util.Random. (:seed opts))
      schema (original 'schema)
      db-options ((original 'db-options) (:dimensions opts))
      dbdir (str root "/jvm-db")
      conn (d/create-conn dbdir schema db-options)]
  (try
    (with-open [out (io/writer (str root "/entities.ednl"))]
      (doseq [ids (partition-all (:batch-size opts) (range 1 (inc records)))]
        (let [rows (mapv #((original 'synthetic-entity) random % opts) ids)]
          (d/transact! conn rows)
          (binding [*out* out]
            (doseq [entity rows]
              (prn (update entity :bench/vector vec)))))))
    (let [db (d/db conn)]
      (with-open [out (io/writer (str root "/queries.ednl"))]
        (binding [*out* out]
          (prn {:schema schema :db-options db-options :options opts})
          (doseq [name [:ave :idoc :fulltext :vector :control]]
            (let [counter (volatile! 0)
                  {:keys [query inputs]} ((original 'workload) name db opts counter)
                  baseline (vec ((original 'execute) false query inputs))
                  baseline-count @counter
                  _ (vreset! counter 0)
                  adaptive (vec ((original 'execute) true query inputs))
                  adaptive-count @counter
                  explanation ((original 'explain) query inputs)
                  inputs (subvec inputs 1)
                  inputs (case name
                           :vector [(vec (first inputs)) (dissoc (second inputs) :vec-filter)]
                           :fulltext [(dissoc (first inputs) :doc-filter)]
                           inputs)]
              (prn {:name name :query query :args inputs :baseline baseline :adaptive adaptive
                    :baseline-count baseline-count :adaptive-count adaptive-count
                    :plan (select-keys explanation [:selected-plan-alternative :access-path-selected?])}))))))
    (finally (d/close conn))))
