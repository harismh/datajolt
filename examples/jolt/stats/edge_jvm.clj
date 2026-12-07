(require '[datalevin.core :as d] '[clojure.edn :as edn]
         '[datalevin.query.cache :as cache] '[datalevin.query.execute :as execute])
(load-file (System/getenv "STATS_EDGE_CASES"))
(let [{:keys [tx schema]} (edn/read-string (slurp (System/getenv "STATS_EDGE_TX")))
      dir (System/getenv "STATS_EDGE_JVM")]
  (with-open [conn (d/get-conn dir schema)] (d/transact! conn tx))
  (with-open [conn (d/get-conn dir)]
    (doseq [[q expected] (stats-edge-cases/cases 3)
            :when (integer? expected)]
      (let [db (d/db conn)]
        (assert (= expected (count (d/q q db)) (execute/count-plan* (cache/parsed-q q) [db]))))))
  (println "STATS-EDGE-JVM-PASSED"))
