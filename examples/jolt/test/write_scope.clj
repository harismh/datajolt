(require '[datalevin.core :as d])
(defn fails? [f] (try (f) false (catch Throwable _ true)))
(let [path (first *command-line-args*)
      get-n #(d/q '[:find ?n . :where [1 :n ?n]] (d/db %))]
  (with-open [c (d/create-conn path {:n {:db/valueType :db.type/long}})]
    (d/transact! c [{:db/id 1 :n 0}])
    (let [escaped (atom nil)]
      (assert (= 2
                 (d/with-transaction [tx c]
                   (reset! escaped tx)
                   (d/transact! tx [[:db/add 1 :n 1]])
                   (d/with-transaction [again tx] (d/transact! again [[:db/add 1 :n 2]]))
                   (assert (= 0 (get-n c)))
                   (assert (fails? #(d/close c)))
                   (get-n tx))))
      (assert (fails? #(get-n @escaped))))
    (assert (= :aborted (d/with-transaction [tx c] (d/transact! tx [[:db/add 1 :n 40]])
                          (assert (= 40 (get-n tx))) (d/abort-transact tx) :aborted)))
    (assert (fails? #(d/with-transaction [tx c] (d/transact! tx [[:db/add 1 :n 72]])
                       (throw (ex-info "force rollback" {})))))
    (assert (= 2 (get-n c)))
    (let [workers (mapv (fn [_] (future (dotimes [_ 6]
                                         (d/with-transaction [tx c]
                                           (let [n (get-n tx)] (d/transact! tx [[:db/add 1 :n (inc n)]]))))))
                        (range 3))]
      (doseq [worker workers] @worker))
    (assert (= 20 (get-n c))))
  (with-open [c (d/get-conn path)] (assert (= 20 (get-n c))))
  (println "ATOMIC-WRITE-SCOPE-PASSED"))
(shutdown-agents)
