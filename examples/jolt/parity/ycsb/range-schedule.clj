(require '[ycsb-bench.workload :as workload])
(import '[java.util Random])

(defn schedule [seed phase operations keyspace]
  (let [rng (Random. (+ seed 1000003 (if (= phase :warmup) 0 999983)))
        mix (get-in workload/workloads [:e :mix])
        space (workload/keyspace 10000)
        options {:field-count 10 :field-length 100}]
    (dotimes [_ operations]
      (case (workload/choose-operation rng mix)
        :insert
        (let [id (workload/reserve-key! space)]
          (workload/record-values rng options)
          (println (str "insert\t" (workload/application-key id)))
          (workload/acknowledge-key! space id))
        :scan
        (let [id (workload/choose-key rng :zipfian keyspace (:visible @space))
              limit (inc (.nextInt rng 100))]
          (println (str "scan\t" (workload/application-key id) "\t" limit)))))))

(doseq [seed (if (seq *command-line-args*) (map parse-long *command-line-args*) [17])]
  (println (str "warmup\t" seed))
  (schedule seed :warmup 20000 12001)
  (println (str "measured\t" seed))
  (schedule seed :measured 100000 20001))
