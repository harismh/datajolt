(require '[datalevin.core :as d]
         '[datalevin.jolt.remote-history :as history])

(def schema
  {:item/id {:db/valueType :db.type/long :db/unique :db.unique/value}
   :item/key {:db/valueType :db.type/tuple :db/tupleAttrs [:item/id :item/code]
              :db/unique :db.unique/value}
   :item/code {:db/valueType :db.type/long}
   :item/target {:db/valueType :db.type/ref :db/unique :db.unique/value}})

(def codes '[:find ?e ?v :where [?e :item/code ?v]])

(let [[path] *command-line-args*]
  ;; Produce an ordinary pre-existing database, with untouched records in the legacy format.
  (with-open [legacy (d/create-conn path schema)]
    (d/transact! legacy [{:db/id 1 :item/id 1 :item/code 10}
                         {:db/id 2 :item/id 2 :item/code 20}]))
  (with-open [owner (d/get-conn path)]
    (d/enable-bounded-remote-writes! owner)
    (let [old @owner
          enumeration (atom 0)]
      (with-redefs-fn
        {(ns-resolve 'datalevin.core 'read-entities)
         (fn [& _] (swap! enumeration inc)
           (throw (ex-info "Whole-entity enumeration is forbidden" {})))}
        (fn []
          (with-open [peer (d/get-conn path)]
            (let [old-peer @peer
                  pinned-result
                  (d/with-db peer
                    (fn [pinned]
                      (d/with-transaction [tx owner]
                        (let [begin @tx
                              staged (:db-after (d/transact! tx [[:db/add 2 :item/code 21]]))]
                          (assert (= 20 (:item/code (d/entity begin 2))))
                          (assert (= 21 (:item/code (d/entity staged 2))))
                          (assert (= 2 (d/entid staged [:item/key [2 21]])))
                          (d/transact! tx [[:db/add 2 :item/code 22]
                                           {:db/id -1 :item/id 3 :item/code 30}
                                           {:db/id -2 :item/id 4 :item/target -1}])
                          (assert (= #{[1 10] [2 21]} (d/q codes staged)))
                          (assert (= #{[1 10] [2 22] [3 30]} (d/q codes @tx)))))
                      (d/q codes pinned)))]
              (assert (= #{[1 10] [2 20]} pinned-result (d/q codes old) (d/q codes old-peer)))
              (assert (= 2 (d/entid old [:item/key [2 20]])))
              (assert (nil? (d/entid @peer [:item/key [2 20]])))
              (d/with-transaction [tx owner]
                (d/transact! tx [[:db/add 1 :item/code 11] [:db.fn/retractEntity 2]])
                (assert (nil? (d/entity @tx 2)))
                (d/abort-transact tx))
              (assert (= #{[1 10] [2 22] [3 30]} (d/q codes @peer)))
              (assert (try
                        (d/with-transaction [tx owner]
                          (d/transact! tx [[:db/add 2 :item/id 1]]))
                        false
                        (catch Exception _ true)))
              (assert (= 22 (:item/code (d/entity @peer 2))))
              (let [ready (promise)
                    continue (promise)
                    read-peer (future
                                (d/with-db peer
                                  (fn [pinned]
                                    (deliver ready true)
                                    @continue
                                    (d/q codes pinned))))]
                @ready
                (try
                  (d/transact! owner [[:db/add 1 :item/code 12]])
                  (finally (deliver continue true)))
                (assert (= #{[1 10] [2 22] [3 30]} @read-peer)))
              (assert (= 10 (:item/code (d/entity old-peer 1))))
              (assert (= 12 (:item/code (d/entity @peer 1))))))
          (d/close owner)
          (assert (= #{[1 10] [2 20]} (d/q codes old)))
          (with-open [reopened (d/get-conn path)]
            (assert (= #{[1 12] [2 22] [3 30]} (d/q codes @reopened))))
          (assert (zero? @enumeration)))))))
(let [[path] *command-line-args*
      probe (fn [f message]
              (try (f) false
                   (catch Exception e (= message (ex-message e)))))]
  (with-open [conn (d/create-conn (str path "-layout")
                                 {:id {:db/valueType :db.type/long}})]
    (d/enable-bounded-remote-writes! conn)
    (assert (probe #(binding [d/*sparse-fill* true]
                      (d/fill-db @conn [(d/datom 1 :id 1)]))
                   "Sparse fill requires a fresh or existing sparse disk store"))
    (assert (probe #(d/fill-transactional-columns! conn "unused" 0)
                   "Typed Datom admission requires a supported single-valued schema without ordinary writes or WAL"))
    (assert (zero? (:revision @conn)))))

(defn historical-reads [database]
  (let [triples (fn [rows] (mapv (juxt :e :a :v) rows))]
    [(d/entid database [:item/id 1])
     (d/q '[:find ?e :in $ ?v :where [?e :item/code ?v]] database 12)
     (triples (d/index-range database :item/code 10 14))
     (triples (d/seek-datoms database :ave :item/code 11 nil 3))
     (triples (d/rseek-datoms database :ave :item/code 14 nil 3))]))

(with-open [c (d/get-conn (str (first *command-line-args*) "-ranges") schema)]
  (d/enable-bounded-remote-writes! c)
  (d/transact! c (mapv (fn [e] {:db/id e :item/id e :item/code (+ 10 e)}) (range 1 9)))
  (let [rng (java.util.Random. 42)
        snapshots
        (mapv (fn [_]
                (let [db @c
                      expected (historical-reads db)
                      e (inc (.nextInt rng 8))]
                  (d/transact! c [[:db/add e :item/code (+ 10 (.nextInt rng 7))]])
                  [db expected]))
              (range 24))]
    (d/transact! c [[:db/retractEntity 1] {:db/id 11 :item/id 1 :item/code 12}])
    (with-redefs [history/visit-eav (fn [& _] (throw (ex-info "Unexpected entity scan" {})))]
      (doseq [[db expected] snapshots]
        (assert (= expected (historical-reads db))))))
  ;; Compare an older store's history across a period without a retraction index.
  (let [old @c
        expected (historical-reads old)]
    (with-redefs [history/record-retractions! (fn [& _] nil)]
      (d/transact! c [[:db/add 11 :item/code 90]]))
    (d/transact! c [[:db/add 11 :item/code 91]])
    (assert (= expected (historical-reads old)))))

(with-open [c (d/get-conn (str (first *command-line-args*) "-overflow")
                          {:tag {:db/valueType :db.type/string}})]
  (d/enable-bounded-remote-writes! c)
  (let [long-value (apply str (repeat 600 "x"))]
    (d/transact! c [{:db/id 1 :tag long-value}])
    (let [old @c]
      (d/transact! c [[:db/add 1 :tag "small"]])
      (assert (= [[1 long-value]] (mapv (juxt :e :v) (d/index-range old :tag nil nil)))))))

(println "BOUNDED-TRANSACTIONAL-HISTORY-VERIFIED")
(shutdown-agents)
