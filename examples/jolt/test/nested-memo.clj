(ns nested-memo
  (:require [datalevin.core :as d]
            [datalevin.jolt.query :as query]))

(let [schema {:person {:db/valueType :db.type/long}
              :tag {:db/valueType :db.type/string}
              :block {:db/valueType :db.type/string}}
      conn (d/create-conn nil schema)
      q '[:find ?p :where [?e :person ?p] [?e :tag ?name]
          (not-join [?name] [?b :block ?name])]
      s '[:find ?p ?value :in $ ?x ?y :where [?e :person ?p] [?e :tag ?name]
          (or-join [?name ?x ?y ?value]
            (and [(= ?name ?x)] [(ground 1) ?value])
            (and [(= ?name ?y)] [(ground 2) ?value]))]]
  (try
    (d/transact! conn [{:db/id 1 :person 1 :tag "a"} {:db/id 2 :person 2 :tag "a"}
                      {:db/id 3 :person 3 :tag "b"} {:db/id 4 :block "b"}])
    (let [before (d/db conn) plan (d/prepare-q before q)]
      (assert (= #{[1] [2]} (d/execute-prepared plan [])))
      (assert (= #{[1 1] [1 2] [2 1] [2 2]} (d/q s before "a" "a")))
      (d/transact! conn [[:db/add 5 :block "a"]])
      (assert (empty? (d/execute-prepared plan [])))
      (assert (= #{[1] [2]} (d/q q before))))
    (let [rules '[[(pair ?x ?y) [?x :person ?y]]]
          before (d/db conn)]
      (with-redefs [query/index-tuples (fn [& _] (throw (ex-info "Unexpected direct-result indexing" {})))]
        (assert (= #{[1 1] [2 2] [3 3]}
                   (d/q '[:find ?x ?y :in $ % :where (pair ?x ?y)] before rules))))
      (assert (= #{[1] [2] [3]} (d/q '[:find ?x :in $ % :where (pair ?x ?x)] before rules))))
    (let [db (d/db conn)
          q '[:find ?p :in $ ?owner :where [?e :person ?p] [?e :tag ?tag]
              (not-join [?tag] [?o :person ?owner] [?o :tag ?tag])]]
      (assert (= #{[3]} (d/q q db 1)))
      (assert (= #{[1] [2]} (d/q q db 3)))
      (assert (= #{[1] [2] [3]} (d/q q db 99))))
    (println "NESTED-REVISION-VERIFIED")
    (finally (d/close conn))))
