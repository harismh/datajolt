(ns kv-wal-public
  (:require [datalevin.core :as d]
            [datalevin.kv :as kv]))

(defn park! [marker]
  (spit marker "ready")
  @(promise))

(defn seed! [db]
  (d/transact-kv db [[:put "rows" "old" 7 :string :long]
                     [:put "other" "keep" 8 :string :long]]))

(defn write! [db]
  (d/transact-kv db [[:put "rows" "new" 9 :string :long]
                     [:del "rows" "old" :string]
                     [:put "other" "changed" 10 :string :long]]))

(defn state [db]
  (let [w (kv/txlog-watermarks db)]
    [(vec (sort (d/list-dbis db)))
     (vec (d/get-range db "rows" [:all] :string :long))
     (vec (d/get-range db "other" [:all] :string :long))
     [(:wal? w) (:write-path-enabled? w) (:durability-profile w)
      (:last-committed-lsn w) (:last-applied-lsn w) (:last-durable-lsn w)]]))

(defn run-phase [phase path profile target]
  (let [db (d/open-kv path (if (= phase "seed")
                             {:mapsize 4 :wal? true :wal-durability-profile (keyword profile)}
                             {}))]
    (try
      (doseq [name ["rows" "other"]] (d/open-dbi db name))
      (case phase
        "seed" (seed! db)
        "ack" (do (write! db) (park! target))
        "read" (spit target (pr-str (state db))))
      (finally (d/close-kv db)))))

(when (seq *command-line-args*)
  (apply run-phase *command-line-args*)
  (shutdown-agents))
