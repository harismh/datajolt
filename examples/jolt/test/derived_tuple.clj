(require '[datalevin.core :as d])
(defn failed? [f] (try (f) false (catch Throwable _ true)))
(let [path (or (first *command-line-args*) (System/getenv "JOLT_TUPLE_DB"))
      shape {:left {:db/valueType :db.type/ref} :right {:db/valueType :db.type/long}
             :pair {:db/valueType :db.type/tuple :db/tupleAttrs [:left :right] :db/unique :db.unique/value}
             :explicit {:db/valueType :db.type/tuple :db/tupleTypes [:db.type/ref :db.type/long]}
             :label {:db/valueType :db.type/string}}
      probe (fn [db] (mapv (juxt :e :v) (d/datoms db :ave :pair)))]
  (with-open [c (d/create-conn path shape)]
    (d/transact! c [{:db/id 1 :left 10} {:db/id 2 :left 10 :right 2}])
    (assert (= [[1 [10 nil]] [2 [10 2]]] (probe @c)))
    (assert (failed? #(d/transact! c [{:db/id 3 :left 10}])))
    (d/transact! c [{:db/id 1 :right 5}])
    (assert (= [[2 [10 2]] [1 [10 5]]] (probe @c)))
    (assert (failed? #(d/transact! c [[:db/add 1 :pair [10 99]]])))
    (assert (empty? (:tx-data (d/transact! c [[:db/retract 1 :pair [10 5]]]))))
    (d/transact! c [[:db/retract 1 :left 10] [:db/retract 1 :right 5]])
    (assert (= [[2 [10 2]]] (probe @c)))
    (d/transact! c [{:db/id 1 :left 14 :right 9} {:db/id [:pair [14 9]] :label "resolved"}])
    (assert (= #{[1]} (d/q '[:find ?e :where [?e :label "resolved"]] @c)))
    (d/transact! c [[:db/retractEntity 10]])
    (assert (= [[2 [nil 2]] [1 [14 9]]] (probe @c)))
    (let [report (d/transact! c [{:db/id -1 :label "referent"}
                                  {:db/id -2 :explicit [-1 4]}])
          e ((:tempids report) -2)
          ref ((:tempids report) -1)]
      (assert (= [ref 4] (:v (first (d/datoms @c :eav e :explicit)))))
      (assert (failed? #(d/transact! c [[:db/add e :explicit [ref "bad"]]])))
      (assert (failed? #(d/transact! c [[:db/add e :explicit [ref]]]))))
    (let [changes (:tx-data (d/transact! c [[:db/add 3 :left 14] [:db/add 3 :right -4]]))]
      (assert (= [[3 :left 14 true] [3 :pair [14 nil] true] [3 :right -4 true]
                  [3 :pair [14 nil] false] [3 :pair [14 -4] true]]
                 (mapv (juxt :e :a :v :added) changes)))))
  (with-open [c (d/get-conn path)]
    (assert (= [[2 [nil 2]] [3 [14 -4]] [1 [14 9]]] (probe @c)))
    (assert (= [[14 -4] [14 9]] (mapv :v (d/index-range @c :pair [14 -9] [14 31])))))
  (println "DERIVED-TUPLE-PASSED"))
