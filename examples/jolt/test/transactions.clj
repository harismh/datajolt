(ns transactions
  (:require [datalevin.core :as d]))

(defn check [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Transaction check failed" {:expected expected :actual actual}))))

(defn fails? [f]
  (try (f) false (catch Exception _ true)))

(let [[dir] *command-line-args*
      schema {:name {:db/valueType :db.type/string}
              :ref {:db/valueType :db.type/ref}
              :tag {:db/valueType :db.type/keyword :db/cardinality :db.cardinality/many}
              :flag {:db/valueType :db.type/boolean}}
      conn (d/create-conn dir schema)
      label (str "東京" (char 0) "🍣")]
  (try
    (check true (identical? conn (d/get-conn dir schema)))
    (with-open [second (d/create-conn dir schema)]
      (check false (identical? conn second))
      (check true (d/conn? second)))
    (let [report (d/transact! conn [{:db/id -1 :ref -2 :tag [:x :y] :flag false}
                                    {:db/id -2 :name label}])
          a (get (:tempids report) -1) b (get (:tempids report) -2)
          snapshot (:db-after report)]
      (check 0 (d/count-datoms (:db-before report) nil nil nil))
      (check #{[a label]} (d/q '[:find ?a ?n :where [?a :ref ?b] [?b :name ?n]] snapshot))
      (check #{[a]} (d/q '[:find ?e :where [?e :flag false]] snapshot))
      (check true (fails? #(d/transact! conn [[:db/add b :name "partial"] [:db/add a :flag 1]])))
      (check #{[label]} (d/q '[:find ?n :where [?e :name ?n]] @conn))
      (check 0 (count (:tx-data (d/transact! conn [[:db/add b :name label]]))))
      (check true (fails? #(d/transact! conn [[:db/add a :ref -12]])))
      (check true (fails? #(d/transact! conn [[:db/add a :tag (keyword "not one token")]])))
      (let [r (d/transact! conn [[:db/retract a :tag :x] [:db/add b :name "replacement"]])]
        (check 3 (count (:tx-data r)))
        (check 2 (d/count-datoms snapshot a :tag nil))
        (check 1 (d/count-datoms (:db-after r) a :tag nil))
        (check #{[b "replacement"]} (d/q '[:find ?e ?n :where [?e :name ?n]] @conn)))
      (check true (fails? #(d/q '[:find ?e :where (or [?e :ref _] [?e :flag true])] @conn))))
    (finally (d/close conn)))
  (d/close conn)
  (check true (d/closed? conn))
  (check true (fails? #(d/db conn)))
  (check true (fails? #(d/create-conn dir {:bad {:db/valueType :db.type/long}})))
  (with-open [conn (d/create-conn dir)]
    (check 4 (d/count-datoms @conn nil nil nil))))
(println :transaction-and-ownership-checks-passed)
