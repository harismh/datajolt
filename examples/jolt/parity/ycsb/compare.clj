(ns ycsb-parity-compare
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.set :as set]
            [clojure.string :as str]))

(def allowed-operations
  {:a #{:read :update}, :b #{:read :update}, :c #{:read}
   :d #{:read :insert}, :e #{:scan :insert}, :f #{:read :rmw}})

(def storage-keys
  [:wal? :write-path-enabled? :durability-profile :layout :record-key
   :insert-semantics :scan-order :scan-start :read-api :scan-api
   :payload-indexes :client-topology :rmw-execution :atomic-rmw?])

(defn require-match [field expected actual]
  (when-not (= expected actual)
    (throw (ex-info "YCSB verification failed" {:field field :expected expected :actual actual}))))

(defn receipt [dir sha runtime mode api workload threads seed]
  (let [file (io/file dir (str/join "-" [sha (name mode) (name api) (name workload)
                                         threads (str seed ".edn")]))
        data (edn/read-string (slurp file))
        config (:configuration data)]
    (require-match :commit sha (get data (keyword (str "datalevin-" (name runtime) "-commit"))))
    (require-match :case [:datalevin mode api workload threads seed]
                   (mapv config [:system :mode :api :workload :threads :seed]))
    data))

(defn check-phase [data phase]
  (let [{:keys [records warmup ops workload]} (:configuration data)
        measured? (= phase :measured)
        snapshot (if measured? data (:warmup data))
        {:keys [validation storage final-sha256]} snapshot
        result (data phase)
        counts (update-vals (:by-operation result) :count)
        committed (:last-committed-lsn storage)]
    (require-match :starting-records records (:starting-records result))
    (require-match :load-count records (get-in snapshot [:load :records]))
    (require-match :completed-operations (if measured? ops warmup) (:operations result))
    (require-match :counted-operations (:operations result) (reduce + 0 (vals counts)))
    (require-match :allowed-operations true (set/subset? (set (keys counts)) (allowed-operations workload)))
    (require-match :validation-status [:passed true (if measured? :post-measurement :post-warmup)]
                   (mapv validation [:status :all-records-checked? :character-checks]))
    (require-match :final-records (+ records (get counts :insert 0)) (:records validation))
    (require-match :strict-writes [true true :strict] (mapv storage [:wal? :write-path-enabled? :durability-profile]))
    (require-match :acknowledged-and-durable true
                   (and (pos-int? committed) (= committed (:last-durable-lsn storage))))
    (require-match :full-field-digest true
                   (boolean (and (string? final-sha256) (re-matches #"[0-9a-f]{64}" final-sha256))))
    {:operations counts :records (:records validation) :sha256 final-sha256
     :validation (dissoc validation :records) :storage (select-keys storage storage-keys)}))

(defn compare-case [native original]
  (let [{:keys [threads workload] :as config} (:configuration original)
        deterministic? (or (= 1 threads) (= :c workload))]
    (require-match :configuration config (:configuration native))
    (into {:api (:api config) :workload workload :threads threads
           :comparison (if deterministic? :exact-final-values :concurrent-invariants)}
          (for [phase [:warmup :measured]]
            (let [jolt (check-phase native phase)
                  jvm (check-phase original phase)]
              (require-match :validation (:validation jvm) (:validation jolt))
              (require-match :storage (:storage jvm) (:storage jolt))
              (when (or deterministic? (not (contains? (allowed-operations workload) :insert)))
                (require-match :operation-mix (:operations jvm) (:operations jolt)))
              (when deterministic?
                (require-match :final-records (:records jvm) (:records jolt))
                (require-match :final-values (:sha256 jvm) (:sha256 jolt)))
              [phase {:jolt (select-keys jolt [:records :operations :sha256])
                      :jvm (select-keys jvm [:records :operations :sha256])}])))))

(defn compare-matrix [jolt-dir jvm-dir jolt-sha jvm-sha mode-name seed-text report]
  (doseq [sha [jolt-sha jvm-sha]]
    (when-not (re-matches #"[0-9a-f]{40}" sha)
      (throw (ex-info "Pass the full engine commit SHA" {:commit sha}))))
  (let [seed (parse-long seed-text)
        mode (keyword mode-name)
        rows (vec (for [threads [1 8], api [:kv :datalog], workload [:a :b :c :d :e :f]]
                    (try
                      (let [args [mode api workload threads seed]
                            jolt (apply receipt jolt-dir jolt-sha :jolt args)
                            jvm (apply receipt jvm-dir jvm-sha :jvm args)]
                        (require-match :published-size [10000 20000 100000 10 100 1 :strict]
                                       (mapv (:configuration jvm)
                                             [:records :warmup :ops :field-count :field-length :batch-size :durability]))
                        (compare-case jolt jvm))
                      (catch Exception ex
                        (throw (ex-info "YCSB case failed"
                                        {:mode mode :api api :workload workload :threads threads :seed seed}
                                        ex))))))
        summary (frequencies (map :comparison rows))]
    (io/make-parents report)
    (spit report (str (pr-str {:jolt-commit jolt-sha :jvm-commit jvm-sha :mode mode
                               :seed seed :summary summary :cases rows}) "\n"))
    (prn :ycsb-verified (count rows) mode seed summary)))

(when (seq *command-line-args*) (apply compare-matrix *command-line-args*))
