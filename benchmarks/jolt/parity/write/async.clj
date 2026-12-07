(ns write-async
  (:require [datalevin.core :as d]))
(def schema {:value {:db/valueType :db.type/long}})

(defn verify! [dir]
  (let [completed (atom #{})]
    (with-open [conn (d/create-conn dir schema {:wal? true :wal-durability-profile :strict})]
      (assert (= {:sample 1} (:tx-meta (d/transact! conn [[:db/add 1 :value 100]] {:sample 1}))))
      (assert (= {:sample 2} (:tx-meta @(d/transact conn [[:db/add 2 :value 200]] {:sample 2}))))
      (let [requests (mapv (fn [id]
                             (let [done (promise)
                                   f (d/transact-async conn [[:db/add id :value (* 100 id)]]
                                                       {:sample id}
                                                       (fn [r] (swap! completed conj id)
                                                         (deliver done (boolean (:db-after r)))))]
                               [id f done]))
                           (range 3 131))]
        (doseq [[id f done] requests]
          (assert (:db-after @f))
          (assert (= true (deref done 30000 false)))))
      (assert (= (set (range 3 131)) @completed)))
    (with-open [conn (d/get-conn dir)]
      (let [rows (set (d/q '[:find ?e ?v :where [?e :value ?v]] @conn))]
        (assert (= (set (map #(vector % (* % 100)) (range 1 131))) rows))
        (println "DATALOG-ASYNC-OK" (count rows) (count @completed))))))
