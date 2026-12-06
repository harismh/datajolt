(ns ldbc-branches
  (:require [datalevin.core :as d]))

(def schema {:primary {:db/valueType :db.type/string} :secondary {:db/valueType :db.type/string}
             :edge {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :label {:db/valueType :db.type/string}})

(defn examples [db]
  (let [relations
        [;; Each edge may satisfy both branches. Locals cannot escape the union.
         (d/q '[:find ?e ?v :where [?e :label _]
                (or-join [?e ?v] [?e :edge ?v]
                         (and [?e :edge ?local] [(ground ?local) ?v]))] db)
         ;; A branch-local ?shadow has the same name as a variable introduced afterwards.
         (d/q '[:find ?e ?shadow :where [?e :label _]
                (not-join [?e] [?e :edge ?shadow] [?shadow :label "x"])
                [?shadow :label "x"]] db)
         (d/q '[:find ?e ?v :where [?e :label _]
                (or-join [?e ?v] [?e :primary ?v]
                         (and (not [?e :primary _]) [?e :secondary ?v]))] db)
         (d/q '[:find ?e ?v :where [?e :label _]
                [(get-some-else $ ?e false :primary :secondary) [_ ?v]]] db)
         (d/q '[:find ?e ?v :where [?e :label _]
                [(get-some $ ?e :primary :secondary) [_ ?v]]] db)
         (d/q '[:find ?e ?a :where [?e :label _]
                [(ground [[1 :a] [2 :b] [3 :c]]) [[?e ?a]]]] db)]]
    (mapv #(vec (sort %)) relations)))

(defn run! []
  (with-open [conn (d/create-conn nil schema)]
    (d/transact! conn [{:db/id 1 :label "a" :edge [2 3] :primary "p" :secondary "s"}
                       {:db/id 2 :label "x" :secondary "q"}
                       {:db/id 3 :label "z" :edge [2]}])
    (let [actual (examples @conn)
          expected [[[1 2] [1 3] [3 2]] [[2 2]] [[1 "p"] [2 "q"]]
                    [[1 "p"] [2 "q"] [3 false]] [[1 "p"] [2 "q"]]
                    [[1 :a] [2 :b] [3 :c]]]]
      (assert (= expected actual) (pr-str actual))
      (println "LDBC-BRANCHES-OK" (pr-str actual)))))
