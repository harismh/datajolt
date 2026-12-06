(require '[datalevin-tpcc.datalevin :as tpcc])
(let [opts {:dir (System/getenv "TPCC_STORE") :warehouses 1 :seed 42 :load-seed 42
            :threads (parse-long (System/getenv "TPCC_THREADS"))
            :txns (parse-long (System/getenv "TPCC_TXNS"))
            :warmup (parse-long (System/getenv "TPCC_WARMUP"))}
      ;; Keep the original transaction, scheduling and accounting functions.
      ;; The measurement wrapper alone bypasses optional host media controls.
      r (tpcc/bench opts {:measure! (fn [f] (f))})]
  (spit (System/getenv "TPCC_RESULT") (pr-str r))
  (println "TPC-C-DRIVER-OK"))
