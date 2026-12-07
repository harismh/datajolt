(ns ycsb-parity-reference
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [ycsb-bench.runner :as runner]
            [ycsb-bench.store :as store]
            [ycsb-bench.workload :as workload])
  (:import [java.io DataOutputStream File OutputStream]
           [java.nio.file Files]
           [java.security DigestOutputStream MessageDigest]
           [java.util HexFormat]))

(defn- digest-field! [^DataOutputStream out ^String field]
  (let [bytes (.getBytes field "UTF-8")]
    (.writeInt out (alength bytes))
    (.write out bytes)))

(defn final-digest [db n]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (with-open [out (DataOutputStream. (DigestOutputStream. (OutputStream/nullOutputStream) md))]
      (doseq [i (range n)]
        (let [key (workload/application-key i)
              fields (store/read-record db key)]
          (digest-field! out key)
          (.writeInt out (count fields))
          (doseq [field fields] (digest-field! out field)))))
    (.formatHex (HexFormat/of) (.digest md))))

(defn with-stores [opts run]
  (store/with-stores opts
    (fn [fresh]
      (run (fn [phase]
             (fresh (fn [db]
                      (let [result (phase db)
                            n (get-in result [:validation :records])]
                        (assert (= :passed (get-in result [:validation :status])))
                        (assoc result :final-sha256 (final-digest db n))))))))))

(defn publish! [^File target receipt]
  (let [temp (File/createTempFile "ycsb-" ".pending" (.getParentFile target))]
    (try
      (binding [*print-length* nil *print-level* nil] (spit temp (pr-str receipt)))
      ;; Readers only see a complete receipt. A second capture cannot replace it.
      (Files/createLink (.toPath target) (.toPath temp))
      (finally (Files/deleteIfExists (.toPath temp))))))

(defn run-matrix [directory jvm-sha mode seed records ops warmup client-counts]
  (let [dir (io/file directory)
        opts (runner/options {:system :datalevin :api :all :mode (keyword mode)
                              :workload :all :client-counts (mapv parse-long (str/split client-counts #","))
                              :seed (parse-long seed) :durability :strict :records (parse-long records)
                              :ops (parse-long ops) :warmup (parse-long warmup)})]
    (.mkdirs dir)
    (doseq [{:keys [api workload threads] :as config} (runner/cases opts)]
      (let [out (io/file dir (str jvm-sha "-" mode "-" (name api) "-" (name workload)
                                  "-" threads "-" seed ".edn"))]
        (when (.exists out) (throw (ex-info "YCSB reference output already exists" {:path (str out)})))
        (let [result (runner/run-case! config {:with-stores with-stores})
              receipt (assoc result :datalevin-jvm-commit jvm-sha)]
          (publish! out receipt)
          (println (name api) (name workload) threads (get-in result [:validation :records]) (:final-sha256 result))
          (flush))))))

(when (seq *command-line-args*)
  (try (apply run-matrix *command-line-args*) (finally (shutdown-agents))))
