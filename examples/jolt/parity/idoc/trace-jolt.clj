(ns idoc-parity.trace-jolt
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [datalevin.core :as d]))

(def schema {:mem/doc {:db/valueType :db.type/idoc :db/domain "memory"}})
(def query '[:find ?e :in $ ?q :where [(idoc-match $ :mem/doc ?q nil) [[?e _ _]]]])

(defn result-ids [database spec]
  (vec (sort (map first (d/q query database spec)))))

(defn check! [expected actual context]
  (when-not (= expected actual)
    (throw (ex-info "IDoc trace mismatch" {:context context
                                           :expected-count (when (coll? expected) (count expected))
                                           :actual-count (when (coll? actual) (count actual))
                                           :expected (if (vector? expected) (take 8 expected) expected)
                                           :actual (if (vector? actual) (take 8 actual) actual)}))))

(defn document [db id] (:mem/doc (d/entity db id)))

(defn replay! [root path workload profile]
  (let [enabled? (not= profile :off)
        options (if enabled? {:wal? true :wal-durability-profile profile
                              :kv-opts {:flags #{:nordahead :notls}}} {:wal? false})
        meta (edn/read-string (slurp (io/file root (str workload "-metadata.edn"))))
        operations (atom {})
        shapes (atom {})]
    (with-open [conn (d/create-conn path schema options)
                input (io/reader (io/file root "docs.ednl"))
                trace (io/reader (io/file root (str workload ".ednl")))]
      (when enabled?
        (let [w (d/txlog-watermarks (d/datalog-kv conn))]
          (assert (= [true true profile] [(:wal? w) (:write-path-enabled? w) (:durability-profile w)]))))
      (doseq [batch (partition-all 1000 (map-indexed
                                        (fn [i row] {:db/id (inc i) :mem/doc (edn/read-string row)})
                                        (line-seq input)))]
        (d/transact! conn (vec batch)))
      (check! (:records meta) (d/count-datoms @conn nil :mem/doc nil) [workload :loaded])
      (println "IDOC-TRACE-LOADED" workload (:records meta))
      (doseq [row (line-seq trace)]
        (let [{:keys [phase operation expected patch query]} (edn/read-string row)
              {:keys [op id spec schedule-index]} operation
              before @conn
              actual (case op
                       :read (document before id)
                       :idoc (result-ids before query)
                       :update (do (d/transact! conn [[:db.fn/patchIdoc id :mem/doc patch]])
                                   (document @conn id))
                       :rmw (let [old (document before id)
                                  score (+ 0.01 (get-in old [:stats :score]))
                                  operations [[:set [:stats :score] score]
                                              [:set [:stats :last_seen] (:last-seen operation)]]]
                              (check! patch operations [workload phase schedule-index :rmw-patch])
                              (d/transact! conn [[:db.fn/patchIdoc id :mem/doc operations]])
                              (document @conn id)))]
          (check! expected actual [workload phase schedule-index op spec])
          (swap! operations update-in [phase op] (fnil inc 0))
          (when spec (swap! shapes update (:type spec) (fnil inc 0))))))
    (check! (:warmup-counts meta) (:warmup @operations) [workload :warmup-counts])
    (check! (:measurement-counts meta) (:measurement @operations) [workload :measurement-counts])
    (check! (:query-shapes meta) @shapes [workload :query-shapes])
    (let [reopen-checks (edn/read-string (slurp (io/file root (str workload "-reopen.edn"))))]
      (with-open [conn (d/get-conn path)
                  final (io/reader (io/file root (str workload "-final.ednl")))]
        (when enabled?
          (let [w (d/txlog-watermarks (d/datalog-kv conn))]
            (assert (= profile (:durability-profile w)))
            (assert (pos? (:last-durable-lsn w)))))
        (d/with-db conn
          (fn [db]
            (doseq [[position row] (map-indexed vector (line-seq final))]
              (check! (edn/read-string row) (document db (inc position))
                      [workload :final-document (inc position)]))
            (doseq [{:keys [spec query expected]} reopen-checks]
              (check! expected (result-ids db query) [workload :reopened spec])))))
      (let [result (assoc meta :jolt-storage (if enabled? profile :dlmdb-sync-without-wal)
                          :reopened-document-checks (:records meta)
                          :reopened-query-checks (count reopen-checks) :status :matched)]
        (spit (io/file root (str workload "-jolt.edn")) (pr-str result))
        (prn result)
        result))))

(let [[root path workload profile] *command-line-args*]
  (replay! root path workload (keyword (or profile "off")))
  (println "IDOC-TRACE-OK" workload))
