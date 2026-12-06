(ns rules-parity
  (:require [datalevin.core :as d]))

(def schema {:edge {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :name {:db/valueType :db.type/string}})

(def rules '[[(tc ?a ?b) [?a :edge ?b]]
             [(tc ?a ?b) [?a :edge ?z] (tc ?z ?b)]
             [(common ?a ?b) (tc ?a ?x) (tc ?b ?x)]])

(defn sorted-rows [rows] (vec (sort-by pr-str rows)))

(let [[dir] *command-line-args*]
  (with-open [conn (d/create-conn dir schema)]
    (d/transact! conn [{:db/id 1 :name "auto" :edge [2]}
                       {:db/id 2 :name "two" :edge [3]}
                       {:db/id 3 :name "three" :edge [1]}])
    (let [db (d/db conn)
          result {:plain (d/q '[:find ?e :where [?e :name "auto"]] db)
                  :tc (sorted-rows (d/q '[:find ?a ?b :in $ % :where (tc ?a ?b)] db rules))
                  :bound (sorted-rows (d/q '[:find ?b :in $ % ?start :where (tc ?start ?b)] db rules 1))
                  :absent (d/q '[:find ?b :in $ % ?start :where (tc ?start ?b)] db rules 99)
                  :nonlinear (sorted-rows (d/q '[:find ?a ?b :in $ % :where (common ?a ?b)] db rules))}]
      (println "PARITY-RESULT" (pr-str result)))))
