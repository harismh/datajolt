(require '[datalevin.core :as d])
(load-file "test/job.clj")
;; Loading definitions resolves reader aliases and exposes the benchmark's own
;; sorted query registry without invoking the dataset importer.
(load-file "../../benchmarks/JOB-bench/src/datalevin_bench/core.clj")

(defn all-results [db items]
  (into {} (map (fn [[id query _]] [id (d/q query db)]) items)))

(let [[corpus dir nullable-dir] *command-line-args*
      value #(var-get (ns-resolve 'datalevin-bench.core %))
      schema (value 'schema)
      items (mapv (fn [id] (let [q (value id)] [id q (job-probe/structure q)]))
                  (value 'queries))]
  (job-probe/check (= 113 (count items)) "Unexpected benchmark size" (count items))
  (with-open [conn (d/get-conn dir schema)]
    (let [empty-db (d/db conn)
          empty-rows (all-results empty-db items)
          empty-shapes (job-probe/shape-controls empty-db)]
      (d/transact! conn job-probe/fixture)
      (let [db (d/db conn)
            populated (all-results db items)]
        (job-probe/join-control db (value 'q-2a))
        (doseq [[id expected] '{q-2a [["Alpha"]], q-16a [["Ada" "Alpha"]],
                               q-13a [["2001" "2.0" "Alpha"]], q-17e [["Ben"]],
                               q-2b [["𐀀"]], q-32a [["sequel" "𐀀" "𐀀"]]}]
          (job-probe/check (= expected (get populated id)) "JVM fixture mismatch" [id populated]))
        (println "JVM-MIN-EMPTY-COUNT" (count (filter (comp empty? val) empty-rows))
                 "OF" (count empty-rows))
        (println "JVM-RESULT-POPULATED-NONEMPTY" (count (filter (comp seq val) populated))
                 "OF" (count populated) "IDS" (pr-str (sort (keys (into {} (filter (comp seq val) populated))))))
        (println "JVM-KNOWN-YEAR" (pr-str (get populated 'q-1a)))
        (println "JVM-NULLABLE-EMPTY" (pr-str (select-keys empty-rows '[q-1a q-1b q-1c q-1d])))
        (println "JVM-NULLABLE-POPULATED" (pr-str (select-keys populated '[q-1a q-1b q-1c q-1d])))
        (let [q1a (value 'q-1a)
              nullable-all-null (do
                                  (with-open [null-conn (d/get-conn nullable-dir schema)]
                                    (d/transact! null-conn job-probe/nullable-fixture))
                                  (with-open [null-conn (d/get-conn nullable-dir schema)]
                                    (d/q q1a (d/db null-conn))))]
          (println "JVM-NULLABLE-Q1A-ALL-NULL" (pr-str nullable-all-null))
          (spit corpus (pr-str {:items items :schema schema
                                :empty empty-rows :populated populated
                                :empty-shapes empty-shapes :populated-shapes (job-probe/shape-controls db)
                                :nullable-all-null nullable-all-null})))))))
