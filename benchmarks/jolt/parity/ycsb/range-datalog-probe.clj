(require '[ycsb-bench.runner :as runner])
(let [[case] (runner/cases (runner/options {:system :datalevin :mode :remote :api :datalog :workload :c
                                           :client-counts [8] :seed 17 :records 100 :ops 160
                                           :warmup 80 :durability :strict}))]
  (try
    (let [result (runner/run-case! case)
          topology (get-in result [:storage :client-topology])]
      (assert (= [:independent 8 8 0] ((juxt :handles :handle-count :read-connections
                                            :dedicated-transaction-connections) topology)))
      (assert (= 160 (get-in result [:measured :operations])))
      (println "DATALOG-INDEPENDENT-EIGHT-VERIFIED" topology))
    (finally (shutdown-agents))))
