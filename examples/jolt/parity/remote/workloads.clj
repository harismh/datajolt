(require '[ycsb-bench.runner :as ycsb]
         '[ycsb-bench.store :as store]
         '[idoc-bench.core :as idoc]
         '[datalevin-tpcc.datalevin :as tpcc])

(let [[workload base output] *command-line-args*
      report
      (case workload
        ("kv" "datalog")
        (let [next-store (atom 0)
              api (keyword workload)
              result
              (ycsb/run-case!
                {:system :datalevin :mode :remote :api api :workload (if (= :kv api) :a :e)
                 :records 24 :ops 30 :warmup 8 :threads 1 :pool-size 1 :field-count 3
                 :field-length 12 :batch-size 8 :value-audit? true}
                {:with-stores
                 (fn [opts run]
                   (run (fn [callback]
                          (let [db (#'store/open-store! api (str base "/ycsb-" (name api) "-" (swap! next-store inc)) opts)]
                            (try (callback db) (finally (store/close-store! db)))))))})]
          (assert (= 30 (get-in result [:measured :operations])))
          (assert (= :passed (get-in result [:validation :status])))
          (assert (= :passed (get-in result [:validation :value-checks :status])))
          result)
        "idoc"
        (let [report (idoc/run-benchmark
                       (assoc idoc/default-opts :dtlv-uri base :records 64 :ops 40
                              :warmup 10 :batch-size 16 :threads 1 :idoc-ratio 100
                              :idoc-trace? true))]
          (assert (= :passed (get-in report [:results 0 :correctness :status])))
          (assert (= 40 (count (get-in report [:results 0 :raw-samples]))))
          (assert (seq (get-in report [:results 0 :idoc-trace])))
          report)
        "tpcc"
        (tpcc/bench {:uri (str base "/tpcc") :warehouses 1 :threads 1 :txns 20
                     :warmup 0 :seed 42 :load-seed 42}
                    {:measure! (fn [f] (f))}))]
  (spit output (pr-str report))
  (println "JOLT-REMOTE-ORIGINAL-WORKLOAD-VERIFIED" workload))
(shutdown-agents)
