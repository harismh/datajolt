(require '[clojure.java.io :as io]
         '[datalevin.core :as d]
         '[datalevin.jolt.digest :as digest]
         '[ycsb-bench.runner :as runner]
         '[ycsb-bench.store :as store]
         '[ycsb-bench.workload :as workload])
(import '[java.io ByteArrayOutputStream DataOutputStream])

(defn field! [^DataOutputStream out ^String text]
  (let [bytes (.getBytes text "UTF-8")]
    (.writeInt out (alength bytes))
    (.write out bytes 0 (alength bytes))))

(defn reopened-digest [directory records]
  (with-open [db (d/open-kv directory {:wal? true :wal-durability-profile :strict})]
    (let [buffer (ByteArrayOutputStream.) out (DataOutputStream. buffer)
          reader (d/prepare-get-value db "records" :string :data)]
      (assert (= records (d/entries db "records")))
      (dotimes [i records]
        (let [key (workload/application-key i)
              fields (d/execute-prepared reader key)]
          (assert (= 10 (count fields)))
          (field! out key)
          (.writeInt out (count fields))
          (doseq [field fields] (field! out field))))
      (apply str (map #(format "%02x" (bit-and (int %) 255)) (digest/sha256 (.toByteArray buffer)))))))

(defn audit-reopen [result root warmup measure]
  (let [server-directory (io/file root "server")]
    (assert (and (string? root) (.isDirectory server-directory)))
    (-> result
        (assoc :final-sha256 (reopened-digest (str (io/file server-directory "ycsb-2")) measure))
        (assoc-in [:warmup :final-sha256]
                  (reopened-digest (str (io/file server-directory "ycsb-1")) warmup)))))

(when (seq *command-line-args*)
  (let [[output revision worker-count] *command-line-args*
        workers (parse-long (or worker-count "1"))
        options (runner/options {:system :datalevin :mode :remote :api :kv :workload :e
                                 :client-counts [workers] :seed 17 :records 10000 :ops 100000
                                 :warmup 20000 :durability :strict :keep-db? true})
        run-phase (fn [db space sampler opts phase operations]
                    (println "YCSB-KV-E-PHASE-START" phase operations)
                    (flush)
                    (let [result (runner/run-phase! db space sampler opts phase operations)]
                      (prn :YCSB-KV-E-PHASE-DONE phase result)
                      (flush)
                      result))]
    (try
      (let [[case] (runner/cases options)
            result (assoc (runner/run-case! case {:run-phase run-phase})
                          :datalevin-jolt-commit revision)
            root (:database-directory result)
            measure (get-in result [:validation :records])
            warmup (get-in result [:warmup :validation :records])]
        (assert (= 20000 (get-in result [:warmup :operations])))
        (assert (= 100000 (get-in result [:measured :operations])))
        (spit (str output ".before-reopen") (pr-str result))
        (println "YCSB-KV-E-CLOSED" root (get-in result [:measured :seconds]))
        (flush)
        (let [audited (audit-reopen result root warmup measure)]
          (spit output (pr-str audited))
          (println "YCSB-KV-E-REOPENED" warmup measure
                   (get-in audited [:warmup :final-sha256]) (:final-sha256 audited))))
      (finally (shutdown-agents)))))
