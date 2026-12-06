(ns transactional-stats-reopen
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [datalevin.core :as d]
            #?@(:jolt [[clojure.data.json :as json]]
                :clj [[datalevin.query :as q]
                      [datalevin.query.cache :as cache]
                      [datalevin.query.execute :as execute]
                      [datalevin.query.plan :as plan]
                      [datalevin.timeout :as timeout]
                      [datalevin.util :as u]
                      [jsonista.core :as json]])))

(defn count-rows [form db]
  #?(:jolt (d/count-query form db)
     :clj (binding [q/*cache?* false u/*reservoir-sampling-seed* 396
                    timeout/*deadline* (timeout/to-deadline 120000)]
            (execute/count-plan* (cache/parsed-q form) [db]))))

(let [[directory output] *command-line-args*
      sha (System/getenv #?(:jolt "STATS_JOLT_SHA" :clj "STATS_JVM_SHA"))
      workload (#?(:jolt json/read-str :clj json/read-value) (slurp (io/file directory "workload.json")))]
  (assert (and sha (re-matches #"[0-9a-f]{40}" sha)))
  (assert (= (range 1 147) (map #(get % "id") workload)))
  (with-open [conn (d/get-conn (str (io/file directory "db")))]
    (let [db @conn
          results (mapv (fn [{:strs [id query answer]}]
                          (let [form (edn/read-string query)
                                start (System/nanoTime)
                                actual (count-rows form db)
                                elapsed (- (System/nanoTime) start)]
                            (when-not (and (= answer actual) (< elapsed 120000000000))
                              (throw (ex-info "STATS count or deadline mismatch"
                                              {:id id :expected answer :actual actual :query-ns elapsed})))
                            {:id id :expected answer :actual actual :query-ns elapsed}))
                        workload)]
      (binding [*print-length* nil *print-level* nil]
        (spit output (pr-str (cond-> {:runtime #?(:jolt :jolt :clj :jvm) :commit sha :results results}
                               #?@(:jolt [true (assoc :revision (:revision db))] :clj [])))))
      (prn :fresh-reopen (count results) :max (apply max (map :actual results))))))

#?(:jolt nil :clj (plan/shutdown-pipe-thread-pool!))
(shutdown-agents)
