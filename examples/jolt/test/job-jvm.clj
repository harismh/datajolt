(require '[datalevin.core :as d])
(load-file "test/job.clj")
;; Loading definitions resolves reader aliases and exposes the benchmark's own
;; sorted query registry without invoking the dataset importer.
(load-file "../../benchmarks/JOB-bench/src/datalevin_bench/core.clj")

(defn min-results [db items]
  (into {} (for [[id query] items :when (job-probe/min-cases id)]
             [id (d/q query db)])))

(let [[corpus dir] *command-line-args*
      value #(var-get (ns-resolve 'datalevin-bench.core %))
      schema (value 'schema)
      items (mapv (fn [id] (let [q (value id)] [id q (job-probe/structure q)]))
                  (value 'queries))]
  (job-probe/check (= 113 (count items)) "Unexpected benchmark size" (count items))
  (with-open [conn (d/get-conn dir schema)]
    (let [empty-db (d/db conn)
          empty-rows (min-results empty-db items)
          empty-shapes (job-probe/shape-controls empty-db)]
      (d/transact! conn job-probe/fixture)
      (let [db (d/db conn)
            populated (min-results db items)]
        (job-probe/join-control db (value 'q-2a))
        (doseq [[id expected] '{q-2a [["Alpha"]], q-16a [["Ada" "Alpha"]],
                               q-13a [["2001" "2.0" "Alpha"]], q-17e [["Ben"]],
                               q-2b [["𐀀"]], q-32a [["sequel" "𐀀" "𐀀"]]}]
          (job-probe/check (= expected (get populated id)) "JVM fixture mismatch" [id populated]))
        (println "JVM-MIN-EMPTY" (pr-str empty-rows))
        (println "JVM-MIN-POPULATED" (pr-str populated))
        (spit corpus (pr-str {:items items :schema schema
                              :empty empty-rows :populated populated
                              :empty-shapes empty-shapes :populated-shapes (job-probe/shape-controls db)}))))))
