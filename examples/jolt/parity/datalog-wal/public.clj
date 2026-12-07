(ns datalog-wal.public
  (:require [datalevin.core :as d]
            [datalevin.kv :as kv]))

(def schema {:x {:db/valueType :db.type/long}})
(defn seed [path profile]
  (with-open [conn (d/create-conn path schema {:wal? true :wal-durability-profile profile
                                               :wal-sync-mode :fsync})]
    (d/transact! conn [[:db/add 1 :x -1]])))

(defn change [conn]
  (d/with-transaction [tx conn]
    (d/transact! tx [[:db/add 1 :x 32]])
    (d/transact! tx [[:db/add 2 :x 64]])))

(defn state [conn]
  [(vec (sort (d/q '[:find ?e ?v :where [?e :x ?v]] @conn)))
   (d/count-datoms @conn nil :x nil)
   (let [w (kv/txlog-watermarks (d/datalog-kv conn))]
     [(:wal? w) (:write-path-enabled? w) (:durability-profile w)])])

(defn park [marker] (spit marker "ready") @(promise))

(defn phase [mode path profile out]
  (if (= "seed" mode)
    (seed path (keyword profile))
    (with-open [c (d/get-conn path)]
      (case mode
        "ack" (do (change c) (park out))
        "read" (spit out (pr-str (state c)))
        "bulk" (do
                 (d/with-transaction [tx c]
                   (d/transact! tx [[:db/add 1 :x 1000]])
                   (d/abort-transact tx))
                 (d/fill-db @c (map #(d/datom (+ 3 %) :x %) (range 4100)))
                 (spit out (pr-str [(d/count-datoms @c nil :x nil)
                                    (:x (d/entity @c 1)) (:x (d/entity @c 4102))])))))))
(when (seq *command-line-args*) (apply phase *command-line-args*) (shutdown-agents))
