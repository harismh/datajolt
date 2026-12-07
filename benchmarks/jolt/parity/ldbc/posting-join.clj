(require '[datalevin.core :as d]
         '[datalevin.jolt.posting-join :as postings])

(let [[dir] *command-line-args*
      schema {:left {:db/valueType :db.type/long :db/cardinality :db.cardinality/many}
              :right {:db/valueType :db.type/string}
              :plain {:db/valueType :db.type/long :db/noindex true}}
      query '[:find ?e :in $ ?l ?r :where [?e :left ?l] [?e :right ?r]]
      unindexed '[:find ?e :in $ ?l ?v :where [?e :left ?l] [?e :plain ?v]]
      db (d/empty-db dir schema)
      input (mapcat (fn [e]
                      (concat [(d/datom e :left 0) (d/datom e :right (str (mod e 3)))
                               (d/datom e :plain (mod e 7))]
                              (when (zero? (mod e 2)) [(d/datom e :left 1)])))
                    (range 1 2201))]
  (binding [d/*sparse-fill* true] (d/fill-db db input))
  (d/close-db db)
  (with-open [c (d/get-conn dir)]
    (let [old (d/db c)
          expected (fn [p] (into #{} (map vector) (filter p (range 1 2201))))
          observe postings/reader
          observed (atom #{})]
      (with-redefs [postings/reader (fn [txn schema]
                                     (let [join (observe txn schema)]
                                       (fn [a v b w]
                                         (let [result (join a v b w)]
                                           (swap! observed conj (if (nil? result) :fallback :indexed))
                                           result))))]
        (d/with-db c (fn [db]
                       (assert (= (expected #(and (even? %) (= 1 (mod % 3)))) (d/q query db 1 "1")))
                       (assert (= (expected #(= 2 (mod % 3))) (d/q query db 0 "2")))
                       (assert (= (expected #(and (even? %) (= 0 (mod % 7)))) (d/q unindexed db 1 0)))
                       (assert (= (into #{} (map (fn [e] [e (str (mod e 3))])) (filter even? (range 1 2201)))
                                  (d/q '[:find ?e ?r :in $ ?l [?r ...] :where [?e :left ?l] [?e :right ?r]]
                                       db 1 ["0" "1" "2" "absent"])))
                       (assert (empty? (d/q query db 70 "1")))))
        (assert (= #{:fallback :indexed} @observed)))
      (d/transact! c [[:db/retract 4 :left 1]])
      (let [old-result (d/q query old 1 "1")]
        (assert (contains? old-result [4]))
        (assert (= (disj old-result [4]) (d/q query (d/db c) 1 "1"))))
      (println "SPARSE-POSTING-INTERSECTION-OK" @observed))))
