(ns predicates
  (:require [datalevin.core :as d]))

(def schema
  {:person/name {:db/valueType :db.type/string}
   :person/age {:db/valueType :db.type/long}})

(defn sorted-rows [rows]
  (vec (sort-by pr-str rows)))

(defn fails? [f]
  (try (f) false (catch Exception _ true)))

(let [[dir] *command-line-args*]
  (with-open [conn (d/create-conn dir schema)]
    (d/transact! conn [{:db/id 1 :person/name "Aki" :person/age 29}
                       {:db/id 2 :person/name "Bo" :person/age 42}
                       {:db/id 3 :person/name "Cleo" :person/age 49}
                       {:db/id 4 :person/name "Dee" :person/age 63}])
    (let [db (d/db conn)
          parameterized
          (d/q '[:find ?e ?name ?age :in $ ?floor
                 :where [(> ?age ?floor)]
                        [?e :person/age ?age]
                        [?e :person/name ?name]
                        [(<= ?age 50)]] db 35)
          numeric-equality
          (d/q '[:find ?e :in $ ?target :where [?e :person/age ?age] [(== ?age ?target)]]
               db 42.0)
          equality
          (d/q '[:find ?e ?name :where [?e :person/name ?name]
                 [(= ?name "Aki")]] db)
          ordered
          (d/q '[:find ?e ?age :where [(>= ?age 40)]
                 [?e :person/age ?age] [(< ?age 60)]] db)
          string-ordered
          (d/q '[:find ?e ?name :where [(> ?name "Bo")]
                 [?e :person/name ?name]] db)
          empty-result
          (d/q '[:find ?e :where [?e :person/age ?age]
                 [(> ?age 100)]] db)
          missing-input-rejected?
          (fails? #(d/q '[:find ?e :in $ ?floor :where
                          [?e :person/age ?age] [(> ?age ?floor)]] db))
          unbound-predicate-rejected?
          (fails? #(d/q '[:find ?age :where
                          [(> ?unknown 3)] [?e :person/age ?age]] db))
          result {:parameterized (sorted-rows parameterized)
                  :equality (sorted-rows equality)
                  :numeric-equality (sorted-rows numeric-equality)
                  :ordered (sorted-rows ordered)
                  :string-ordered (sorted-rows string-ordered)
                  :empty empty-result
                  :missing-input-rejected? missing-input-rejected?
                  :unbound-predicate-rejected? unbound-predicate-rejected?}]
      (println "PARITY-RESULT" (pr-str result)))))
