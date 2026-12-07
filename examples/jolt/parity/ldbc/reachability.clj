(ns ldbc-reachability
  (:require [datalevin.core :as d]
            [ldbc-snb-bench.queries.interactive :as interactive]
            [ldbc-snb-bench.schema :as schema]))

(defn verify! []
  (with-open [conn (d/create-conn nil schema/schema)]
    (d/transact! conn
                 [{:db/id 101 :person/id 1}
                  {:db/id 102 :person/id 2 :person/firstName "Alice" :person/lastName "Park"}
                  {:db/id 103 :knows/person1 101 :knows/person2 102}
                  {:db/id 201 :tagclass/name "Family"}
                  {:db/id 202 :tagclass/isSubclassOf 201}
                  {:db/id 203 :tagclass/isSubclassOf 202}
                  {:db/id 211 :tag/hasType 201 :tag/name "Root"}
                  {:db/id 212 :tag/hasType 203 :tag/name "Deep"}
                  {:db/id 300 :message/isContainedIn 400 :message/hasTag [211 212]}
                  {:db/id 301 :message/hasCreator 102 :message/replyOf 300}
                  {:db/id 302 :message/hasCreator 102 :message/replyOf 300}])
    (let [{:keys [query rules]} interactive/ic12
          rows (d/q query @conn rules 1 "Family")]
      (assert (= [[2 "Alice" "Park" #{"Root" "Deep"} 2]] rows) (pr-str rows))
      (println "LDBC-IC12-RECURSIVE-OK" (pr-str rows)))
    (d/transact! conn [[:db/add 201 :tagclass/isSubclassOf 203]])
    (let [q '[:find ?dest :in $ % ?name :where [?start :tagclass/name ?name] (path ?start ?dest)]
          rules '[[(path ?a ?b) [(ground ?a) ?b]]
                  [(path ?a ?b) [?b :tagclass/isSubclassOf ?a]]
                  [(path ?a ?b) (path ?a ?mid) [?b :tagclass/isSubclassOf ?mid]]]]
      (assert (= #{[201] [202] [203]} (set (d/q q @conn rules "Family"))))
      (println "LDBC-REACHABILITY-CYCLE-OK"))
    (let [ancestry '[[(marked ?a ?b) [?a :tagclass/name "Family"] [(ground ?a) ?b]]
                     [(marked ?a ?b) [?a :tagclass/isSubclassOf ?middle] (marked ?middle ?b)]]
          forward '[:find ?b :in $ % ?a :where (marked ?a ?b)]
          backward '[:find ?a :in $ % ?b :where (marked ?a ?b)]]
      (assert (= #{[201]} (set (d/q forward @conn ancestry 203))))
      (assert (= #{[201] [202] [203]} (set (d/q backward @conn ancestry 201))))
      (assert (empty? (d/q backward @conn ancestry 202)))
      (println "MARKED-REACHABILITY-DIRECTIONS-OK"))))
