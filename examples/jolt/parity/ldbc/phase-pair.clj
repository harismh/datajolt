(require '[clojure.edn :as edn] '[clojure.java.io :as io] '[ldbc-snb-bench.comparison :as comparison])
(let [[out & groups] *command-line-args*
      read-report (fn [group role] (edn/read-string (slurp (io/file group role "report.edn"))))
      summaries (mapv (fn [group]
                        (comparison/verify-independent-pass (read-report group "warmup")
                                                            (read-report group "measurement")))
                      groups)]
  (assert (= 21 (reduce + (map :result-count summaries))))
  (spit out (pr-str summaries))
  (println "LDBC-INDEPENDENT-PASSES-VERIFIED" (count groups) (mapv :result-count summaries)))
