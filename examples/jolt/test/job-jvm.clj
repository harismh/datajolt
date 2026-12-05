(require '[datalevin.core :as d])
(load-file "test/job.clj")
;; Load the real benchmark namespace, including reader aliases and the published
;; sorted query registry. Loading definitions does not invoke its importer.
(load-file "../../benchmarks/JOB-bench/src/datalevin_bench/core.clj")
(let [[corpus dir] *command-line-args*
      ids (var-get (ns-resolve 'datalevin-bench.core 'queries))
      items (mapv (fn [id]
                    (let [query (var-get (ns-resolve 'datalevin-bench.core id))]
                      [id query (job-probe/structure query)]))
                  ids)
      q2a (var-get (ns-resolve 'datalevin-bench.core 'q-2a))]
  (job-probe/check (= 113 (count items)) "Unexpected benchmark size" (count items))
  (spit corpus (pr-str items))
  (with-open [conn (d/get-conn dir job-probe/fixture-schema)]
    (d/transact! conn job-probe/fixture)
    (let [db (d/db conn)
          original (d/q q2a db)]
      (job-probe/join-control db q2a)
      (job-probe/check (= [["Alpha"]] (vec original)) "Original JVM q-2a result" original)
      (println "JVM-2A-ORIGINAL" (pr-str original)))))
