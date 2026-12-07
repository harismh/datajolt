(require '[datalevin.core :as d] '[clojure.string :as str])
(load-file "../../test/jolt/job.clj")
(load-file "full/extract.clj")
(let [[benchmark db-path references stream schema-file] *command-line-args*]
  (load-file benchmark)
  (let [lookup #(var-get (ns-resolve 'datalevin-bench.core %))
        schema (lookup 'schema)
        attrs (vec (sort (keys schema)))
        attr-ids (zipmap attrs (range))
        items (mapv (fn [id] [id (lookup id)]) (lookup 'queries))
        kinds {:db.type/long "l" :db.type/string "s" :db.type/ref "r"}]
    (with-open [conn (d/get-conn db-path schema)]
      (d/transact! conn job-probe/fixture))
    (with-open [conn (d/get-conn db-path)]
      (let [db (d/db conn)
            facts (d/datoms db :eav)
            results (into {} (map (fn [[id query]] [id (d/q query db)]) items))]
        (assert (= 165 (count facts)))
        (assert (= 26 (count (filter seq (vals results)))))
        (assert (= 113 (count items) (count results)))
        (with-open [out (java.io.DataOutputStream. (java.io.FileOutputStream. stream))]
          (doseq [fact facts] (job-extract/write-fact! out attr-ids schema fact)))
        (spit schema-file (str/join "\n" (map #(str % "\t" (kinds (get-in schema [% :db/valueType]))) attrs)))
        (spit references (pr-str {:schema schema :items items :jvm results}))))))
