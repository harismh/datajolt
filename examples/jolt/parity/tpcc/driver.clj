(require '[datalevin-tpcc.datalevin :as tpcc])
(let [uri (System/getenv "TPCC_URI")
      opts (cond-> {:dir (System/getenv "TPCC_STORE")
                    :warehouses (parse-long (or (System/getenv "TPCC_WAREHOUSES") "1"))
                    :seed 42 :load-seed 42
                    :threads (parse-long (System/getenv "TPCC_THREADS"))
                    :txns (parse-long (System/getenv "TPCC_TXNS"))
                    :warmup (parse-long (System/getenv "TPCC_WARMUP"))}
             (seq uri) (assoc :uri uri))
      ;; Keep the original transaction, scheduling and accounting functions.
      ;; The measurement wrapper alone bypasses optional host media controls.
      r (tpcc/bench opts {:measure! (fn [f] (f))})]
  (spit (System/getenv "TPCC_RESULT") (pr-str r))
  (println "TPC-C-DRIVER-OK"))
