(ns shared-connections (:require [datalevin.core :as d]))

(defn fails? [f] (try (f) false (catch Throwable _ true)))
(let [[path] *command-line-args*
      schema {:n {:db/valueType :db.type/long}}
      opts {:wal? true :wal-durability-profile :strict}
      a (d/create-conn path schema opts)
      b (d/create-conn path schema opts)
      c (d/create-conn path nil opts)]
  (assert (not (identical? a b)))
  (d/transact! a [[:db/add 1 :n 0]])
  (let [snapshot @b
        jobs (mapv (fn [conn]
                     (future (dotimes [_ 16]
                               (d/with-transaction [tx conn]
                                 (let [prior (:n (d/entity @tx 1))]
                                   (d/transact! tx [[:db/add 1 :n (inc prior)]]))))))
                   [a b c])]
    (doseq [job jobs] @job)
    (assert (= 0 (:n (d/entity snapshot 1))))
    (assert (= 48 (:n (d/entity @a 1))))
    (d/with-transaction [tx b]
      (assert (fails? #(d/transact! c [[:db/add 1 :n -10]])))
      (assert (fails? #(d/close a))))
    (d/with-db b (fn [_] (assert (fails? #(d/close a)))))
    (d/close a)
    (assert (and (d/closed? a) (d/conn? b) (fails? #(d/db a))))
    (d/close-db @b)
    (assert (and (d/closed? b) (d/conn? c)))
    (d/close c)
    (with-open [r (d/get-conn path)] (assert (= 48 (:n (d/entity @r 1))))))
  (println "SHARED-CONNECTIONS-OK")
  (shutdown-agents))
