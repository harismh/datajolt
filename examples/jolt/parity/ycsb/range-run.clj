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
              fields (d/execute-prepared reader [key])]
          (assert (= 10 (count fields)))
          (field! out key)
          (.writeInt out (count fields))
          (doseq [field fields] (field! out field))))
      (apply str (map #(format "%02x" (bit-and (int %) 255)) (digest/sha256 (.toByteArray buffer)))))))

(let [[output revision] *command-line-args*
      options (runner/options {:system :datalevin :mode :remote :api :kv :workload :e
                               :client-counts [1] :seed 17 :records 10000 :ops 100000
                               :warmup 20000 :durability :strict :keep-db? true})]
  (try
    (let [[case] (runner/cases options)
          result (runner/run-case! case)
          root (:database-directory result)
          measure (get-in result [:validation :records])
          warmup (get-in result [:warmup :validation :records])
          server-directory (io/file root "server")]
      (assert (and (string? root) (.isDirectory server-directory)))
      (assert (= 20000 (get-in result [:warmup :operations])))
      (assert (= 100000 (get-in result [:measured :operations])))
      (println "YCSB-KV-E-CLOSED" root (get-in result [:measured :seconds]))
      (flush)
      (let [result (-> result
                       (assoc :datalevin-jolt-commit revision
                              :final-sha256 (reopened-digest (str (io/file server-directory "ycsb-2")) measure))
                       (assoc-in [:warmup :final-sha256]
                                 (reopened-digest (str (io/file server-directory "ycsb-1")) warmup)))]
        (spit output (pr-str result))
        (println "YCSB-KV-E-REOPENED" warmup measure
                 (get-in result [:warmup :final-sha256]) (:final-sha256 result))))
    (finally (shutdown-agents))))
