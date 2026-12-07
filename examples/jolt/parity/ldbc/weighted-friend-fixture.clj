(require '[datalevin.core :as d]
         '[ldbc-snb-bench.queries.interactive :as ic])

(def schema
  {:person/hasInterest {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
   :message/hasTag {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
   :person/birthday {:db/valueType :db.type/instant}})

(defn person [eid id name]
  {:db/id eid :person/id id :person/firstName name :person/lastName "Fixture"
   :person/gender "female" :person/isLocatedIn 20
   :person/birthday #inst "1990-01-25T00:00:00Z"})

(defn knows [eid from to]
  {:db/id eid :knows/person1 from :knows/person2 to})

(let [[path] *command-line-args*]
  (with-open [conn (d/create-conn path schema)]
    (d/transact! conn
      [{:db/id 20 :place/name "Fixture City"}
       (assoc (person 1 10 "Start") :person/hasInterest [50 51])
       (person 2 20 "Middle") (person 3 30 "Zero Posts") (person 4 40 "Two Tags")
       (person 5 50 "Direct Excluded") (person 6 60 "Second Middle")
       (knows 100 1 2) (knows 101 2 3)])
    (assert (= [["Zero Posts" 0]]
               (mapv (fn [[_ first-name _ score]] [first-name score]) (d/q (:query ic/ic10) @conn 10 1))))
    (assert (empty? (d/q (:query ic/ic10) @conn 40 1)))
    (d/transact! conn
      [(knows 103 1 6) (knows 104 2 4) (knows 105 6 4)
       (knows 106 1 5) (knows 107 2 5)
       {:db/id 200 :message/hasCreator 4 :message/isContainedIn 21 :message/hasTag [50 51]}
       {:db/id 201 :message/hasCreator 4 :message/replyOf 200 :message/hasTag [50]}
       {:db/id 202 :message/hasCreator 5 :message/isContainedIn 21 :message/hasTag [50 51]}])
    (assert (= [["Two Tags" 1] ["Zero Posts" 0]]
               (mapv (fn [[_ first-name _ score]] [first-name score]) (d/q (:query ic/ic10) @conn 10 1))))
    (println "LDBC-WEIGHTED-FRIEND-FIXTURE-OK")))
