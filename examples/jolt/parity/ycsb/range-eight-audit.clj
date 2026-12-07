(require '[clojure.edn :as edn]
         '[clojure.java.io :as io]
         '[datalevin.core :as d]
         '[ycsb-bench.workload :as workload])

(let [[run-receipt output] *command-line-args*
      run (edn/read-string (slurp run-receipt))
      config (:configuration run)
      {:keys [records seed]} config
      directory (:database-directory run)
      phases (for [[phase database] [[:warmup "ycsb-1"] [:measured "ycsb-2"]]]
               (let [observed (if (= :warmup phase) (:warmup run) run)
                     final-count (get-in observed [:validation :records])
                     writes (edn/read-string (slurp (str run-receipt "." (name phase) "-insert-inputs")))
                     path (str (io/file directory "server" database))]
                 (assert (= (set (keys writes)) (set (range records final-count))))
                 (with-open [db (d/open-kv path {:wal? true :wal-durability-profile :strict})]
                   (assert (= final-count (d/entries db "records")))
                   (let [lookup (d/prepare-get-value db "records" :string :data)]
                     (dotimes [ordinal final-count]
                       (let [key (workload/application-key ordinal)
                             expected (if (< ordinal records)
                                        (workload/initial-values seed ordinal config)
                                        (get writes ordinal))
                             actual (d/execute-prepared lookup key)]
                         (when-not (= expected actual)
                           (throw (ex-info "Reopened original input differs from stored fields"
                                           {:phase phase :ordinal ordinal :key key})))))))
                 [phase {:original-initial-inputs records
                         :actual-captured-insert-inputs (count writes)
                         :exact-reopened-records final-count
                         :all-ten-fields-match true
                         :reopened-sha256 (:final-sha256 observed)}]))
      result (into {:revision (:datalevin-jolt-commit run) :audit :new-process-after-server-exit}
                   phases)]
  (spit output (str (pr-str result) "\n"))
  (prn result))
