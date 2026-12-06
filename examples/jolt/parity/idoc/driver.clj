(require '[clojure.edn :as edn] '[idoc-bench.core :as idoc])

(let [opts (assoc idoc/default-opts
             :system :datalevin :records (parse-long (System/getenv "IDOC_RECORDS"))
             :workload (keyword (System/getenv "IDOC_WORKLOAD"))
             :durability-profile (keyword (System/getenv "IDOC_DURABILITY"))
             :run-role (keyword (System/getenv "IDOC_ROLE"))
             :threads (parse-long (System/getenv "IDOC_THREADS"))
             :warmup (parse-long (System/getenv "IDOC_WARMUP")) :ops (parse-long (System/getenv "IDOC_OPS"))
             :dir (System/getenv "IDOC_STORE") :keep-db? false :idoc-trace? true)
      opts (if-let [uri (System/getenv "IDOC_REMOTE_URI")] (assoc opts :dtlv-uri uri) opts)
      report (idoc/run-benchmark opts)
      result (first (:results report))
      n (count (:raw-samples result))]
  (assert (= (:ops opts) n))
  (assert (= :passed (get-in result [:correctness :status])))
  ;; Upstream's remote clients do not receive server-local IDoc trace counters.
  (when-not (= "true" (System/getenv "IDOC_JVM_REMOTE"))
    (assert (pos? (reduce + 0 (map :count (vals (:idoc-trace result)))))))
  ;; Persist exact protocol and verification data, retaining timings separately.
  (spit (System/getenv "IDOC_RESULT")
        (pr-str (update report :results
                  #(mapv (fn [x] (assoc (dissoc x :raw-samples) :sample-count n)) %))))
  (println "IDOC-ORIGINAL-DRIVER-OK"))
