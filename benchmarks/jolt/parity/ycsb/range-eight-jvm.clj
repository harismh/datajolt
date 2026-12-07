(require '[clojure.java.io :as io]
         '[datalevin.util :as util]
         '[ycsb-bench.runner :as runner]
         '[ycsb-bench.store :as store])

(let [[output revision] *command-line-args*
      reference (str (io/file (.getParentFile (io/file *file*)) "reference.clj"))
      _ (binding [*command-line-args* nil] (load-file reference))
      digest (resolve 'ycsb-parity-reference/final-digest)
      open-store (ns-resolve 'ycsb-bench.store 'open-application-key-store!)
      options (runner/options {:system :datalevin :mode :remote :api :kv :workload :e
                               :client-counts [8] :seed 17 :records 10000 :ops 100000
                               :warmup 20000 :durability :strict :keep-db? true})]
  (try
    (let [[case] (runner/cases options)
          result (runner/run-case! case)
          _ (spit (str output ".before-reopen") (str (pr-str result) "\n"))
          root (:database-directory result)
          audit (fn [db-name records]
                  (let [directory (io/file root "server" (util/hexify-string db-name))
                        _ (assert (.isFile (io/file directory "data.mdb")))
                        db (open-store :kv (str directory)
                                       {:workload :e :wal? true :wal-durability-profile :strict})]
                    (try
                      (assert (= records (store/record-count db)))
                      (digest db records)
                      (finally (store/close-store! db)))))
          completed (-> result
                        (assoc :datalevin-jvm-commit revision
                               :final-sha256 (audit "ycsb-2" (get-in result [:validation :records])))
                        (assoc-in [:warmup :final-sha256]
                                  (audit "ycsb-1" (get-in result [:warmup :validation :records]))))]
      (assert (= 20000 (get-in result [:warmup :operations])))
      (assert (= 100000 (get-in result [:measured :operations])))
      (spit output (str (pr-str completed) "\n"))
      (prn :JVM-REMOTE-KV-E8-REOPENED
           (get-in result [:storage :server :pid])
           (:final-sha256 completed) (get-in completed [:warmup :final-sha256])))
    (finally (shutdown-agents))))
