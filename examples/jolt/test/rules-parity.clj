(ns rules-parity
  (:require [datalevin.core :as d]))

(def schema {:edge {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :par {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :sib {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :d1 {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :d2 {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :c2 {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :c3 {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :c4 {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :name {:db/valueType :db.type/string}})

(def rules '[[(tc ?a ?b) [?a :edge ?b]]
             [(tc ?a ?b) [?a :edge ?z] (tc ?z ?b)]
             [(common ?a ?b) (tc ?a ?x) (tc ?b ?x)]])
(def sg-rules '[[(sg ?x ?y) [?x :sib ?y]]
                [(sg ?x ?y) [?x :par ?z] (sg ?z ?z1) [?y :par ?z1]]])
(def join1-rules '[[(c1 ?x ?y) [?x :d1 ?z] [?z :d2 ?y]]
                   [(b2 ?x ?y) [?x :c3 ?z] [?z :c4 ?y]]
                   [(b1 ?x ?y) (c1 ?x ?z) [?z :c2 ?y]]
                   [(a ?x ?y) (b1 ?x ?z) (b2 ?z ?y)]])
(def ground-rules '[[(copy ?e ?v) [?e :name _] [(ground ?e) ?v]]])

(defn sorted-rows [rows] (vec (sort-by pr-str rows)))

(let [[dir] *command-line-args*]
  (with-open [conn (d/create-conn dir schema)]
    (d/transact! conn [{:db/id 1 :name "auto" :edge [2] :par [2] :sib [1]}
                       {:db/id 2 :name "two" :edge [3] :par [3]}
                       {:db/id 3 :name "three" :edge [1] :par [1]}
                       {:db/id 4 :d1 [5]}
                       {:db/id 5 :d2 [6]}
                       {:db/id 6 :c2 [7] :c4 [1]}
                       {:db/id 7 :c3 [6]}])
    (let [db (d/db conn)
          result {:plain (d/q '[:find ?e :where [?e :name "auto"]] db)
                  :tc (sorted-rows (d/q '[:find ?a ?b :in $ % :where (tc ?a ?b)] db rules))
                  :bound (sorted-rows (d/q '[:find ?b :in $ % ?start :where (tc ?start ?b)] db rules 1))
                  :absent (d/q '[:find ?b :in $ % ?start :where (tc ?start ?b)] db rules 99)
                  :nonlinear (sorted-rows (d/q '[:find ?a ?b :in $ % :where (common ?a ?b)] db rules))
                  :ground (sorted-rows (d/q '[:find ?e ?v :in $ % :where (copy ?e ?v)] db ground-rules))
                  :sg (sorted-rows (d/q '[:find ?x ?y :in $ % :where (sg ?x ?y)] db sg-rules))
                  :join1 (into {} (for [pred [:a :b1 :b2]]
                                    [pred (sorted-rows
                                            (d/q (list :find '?a '?b :in '$ '% :where
                                                       (list (symbol (name pred)) '?a '?b))
                                                 db join1-rules))]))}]
      (println "PARITY-RESULT" (pr-str result)))))
