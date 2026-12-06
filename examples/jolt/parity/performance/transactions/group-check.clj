(require '[clojure.edn :as edn] '[clojure.java.io :as io])

(defn totals [histogram]
  [(reduce + (vals histogram))
   (reduce-kv (fn [total size n] (+ total (* size n))) 0 histogram)])

(let [[native-path jvm-path] *command-line-args*
      reports (mapv (fn [p] (with-open [in (io/reader p)]
                              (mapv edn/read-string (line-seq in))))
                    [native-path jvm-path])]
  (assert (= [12 12] (mapv count reports)))
  (doseq [[native jvm] (apply map vector reports)]
    (assert (= (select-keys native [:api :label :requests :reopened-rows :exact-reopened-fields])
               (select-keys jvm [:api :label :requests :reopened-rows :exact-reopened-fields])))
    (doseq [{:keys [trace callbacks after runtime committed-lsn-delta requests]} [native jvm]]
      (assert (= callbacks requests))
      (assert (= (:last-committed-lsn after) (:last-durable-lsn after) (:last-applied-lsn after)))
      (when trace
        (case runtime
          :jolt (assert (= committed-lsn-delta (:native-commits trace)
                           (:explicit-segment-forces trace) (get-in trace [:append-lsns :count])))
          :jvm (do
                 (assert (= committed-lsn-delta (get-in trace [:append-first-lsns :count])
                            (first (totals (:native-commit-descriptor-sizes trace)))
                            (first (totals (:wal-body-group-sizes trace)))
                            (get-in trace [:publishing-phases :wal-complete])
                            (get-in trace [:publishing-phases :native-committed])))
                 (assert (= requests (second (totals (:async-combine-sizes trace)))))))))
    (when (:trace? native)
      (prn (:api native) (:label native)
           {:native-commits (:committed-lsn-delta native)
            :jvm-commits (:committed-lsn-delta jvm)})))
  (println "STRICT-GROUP-COMMIT-ACCOUNTING-EXACT"))
