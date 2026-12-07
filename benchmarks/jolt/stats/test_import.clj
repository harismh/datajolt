(require '[datalevin.jolt.columns :as columns])

(dotimes [_ 2]
  (with-open [db (columns/open-db (System/getenv "STATS_TEST_SNAPSHOT"))]
    (assert (some? db))))

(println "STATS-IMPORT-REOPEN-OK")
