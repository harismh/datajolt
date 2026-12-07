(require '[clojure.java.io :as io]
         '[ycsb-bench.runner :as runner]
         '[ycsb-bench.workload :as workload])

(let [[output revision] *command-line-args*
      run-phase runner/run-phase!
      reserve workload/reserve-key!
      values workload/record-values
      underlying (str (io/file (.getParentFile (io/file *file*)) "range-run.clj"))]
  (binding [*command-line-args* [output revision "8"]]
    (with-redefs
      [runner/run-phase!
       (fn [db space sampler opts phase operations]
         (let [pending (atom {})
               inserts (atom {})
               result
               (with-redefs
                 [workload/reserve-key!
                  (fn [state]
                    (let [ordinal (reserve state)]
                      (swap! pending assoc (Thread/currentThread) ordinal)
                      ordinal))
                  workload/record-values
                  (fn [rng options]
                    (let [fields (values rng options)
                          thread (Thread/currentThread)
                          ordinal (get @pending thread)]
                      (assert (some? ordinal))
                      (swap! pending dissoc thread)
                      (swap! inserts assoc ordinal fields)
                      fields))]
                 (run-phase db space sampler opts phase operations
                            (get-in workload/workloads [:e :mix])))]
           (assert (empty? @pending))
           (assert (= (get-in result [:by-operation :insert :count]) (count @inserts)))
           (spit (str output "." (name phase) "-insert-inputs") (pr-str @inserts))
           result))]
      (load-file underlying))))
