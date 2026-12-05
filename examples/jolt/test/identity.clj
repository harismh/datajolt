(ns identity-test
  (:require [datalevin.core :as d]))

(def schema
  {:account/email {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :account/handle {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :account/name {:db/valueType :db.type/string}
   :account/friend {:db/valueType :db.type/ref}
   :account/friends {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}})

(defn check [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Identity transaction parity mismatch"
                    {:expected expected :actual actual}))))

(defn fails? [f]
  (try (f) false (catch Exception _ true)))

(defn rows [db]
  (vec (sort-by pr-str
                (d/q '[:find ?e ?email ?handle ?name :where
                       [?e :account/email ?email]
                       [?e :account/handle ?handle]
                       [?e :account/name ?name]] db))))

(let [[dir] *command-line-args*]
  (let [conn (d/create-conn dir schema)]
    (try
      (d/transact! conn [{:db/id 10 :account/email "alice@example.test"
                          :account/handle "alice" :account/name "Alice"}
                         {:db/id 20 :account/email "bob@example.test"
                          :account/handle "bob" :account/name "Bob"}])
      ;; No-id and negative-tempid maps both resolve an existing identity.
      (let [no-id-report (d/transact! conn [{:account/email "alice@example.test"
                                            :account/name "Alice Updated"}])
            tempid-report (d/transact! conn [{:db/id -1
                                              :account/email "alice@example.test"
                                              :account/name "Alice By Tempid"}])]
        (check 10 (get (:tempids tempid-report) -1))
        (check true (map? no-id-report))
        (check [[10 "alice@example.test" "alice" "Alice By Tempid"]
                [20 "bob@example.test" "bob" "Bob"]]
               (rows @conn)))
      ;; Vector additions upsert existing identities; two tempids asserting the
      ;; same new identity resolve to one allocated entity.
      (let [existing-upsert
            (d/transact! conn [[:db/add -2 :account/email "alice@example.test"]
                               [:db/add -2 :account/name "Alice By Vector"]])
            new-upsert
            (d/transact! conn [[:db/add -3 :account/email "d@example.test"]
                               [:db/add -4 :account/email "d@example.test"]
                               [:db/add -4 :account/name "D"]
                               [:db/add -3 :account/handle "d"]])
            repeated-upsert
            (d/transact! conn [[:db/add -5 :account/email "e@example.test"]
                               [:db/add -5 :account/email "e@example.test"]
                               [:db/add -5 :account/handle "e"]
                               [:db/add -5 :account/name "E"]])]
        (check 10 (get (:tempids existing-upsert) -2))
        (check 21 (get (:tempids new-upsert) -3))
        (check 21 (get (:tempids new-upsert) -4))
        (check 22 (get (:tempids repeated-upsert) -5)))
      ;; Lookup refs resolve as entity IDs and as ref attribute values.
      (d/transact! conn [{:db/id [:account/email "alice@example.test"]
                          :account/name "Alice By Lookup"}
                         {:db/id 30 :account/email "holder@example.test"
                          :account/handle "holder" :account/name "Holder"
                          :account/friend [:account/email "alice@example.test"]
                          :account/friends [:account/email "bob@example.test"]}])
      ;; A ref lookup can use an identity asserted earlier in the same tx.
      (d/transact! conn [{:db/id 23 :account/email "local@example.test"
                          :account/handle "local" :account/name "Local"}
                         [:db/add 30 :account/friends [:account/email "local@example.test"]]])
      (check 23 (d/q '[:find ?friend . :where
                       [?e :account/email "holder@example.test"]
                       [?e :account/friends ?friend]
                       [?friend :account/name "Local"]] @conn))
      (d/transact! conn [[:db/retract 23 :account/email "local@example.test"]])
      (let [db @conn
            lookup-id (d/q '[:find ?e . :where [?e :account/name "Alice By Lookup"]] db)
            friend (d/q '[:find ?friend . :where
                          [?e :account/email "holder@example.test"]
                          [?e :account/friend ?friend]] db)]
        (check 10 lookup-id)
        (check 10 friend))
      ;; A conflict after a valid earlier operation must roll the entire tx back.
      (let [before (rows @conn)
            explicit-collision?
            (fails? #(d/transact! conn [[:db/add 10 :account/name "must roll back"]
                                        {:db/id 99 :account/email "alice@example.test"
                                         :account/name "Conflict"}]))
            vector-collision-after-add?
            (fails? #(d/transact! conn [[:db/add 10 :account/name "must also roll back"]
                                        [:db/add 998 :account/email "alice@example.test"]]))
            two-identities-conflict?
            (fails? #(d/transact! conn [{:db/id -8
                                         :account/email "alice@example.test"
                                         :account/handle "bob"}]))
            explicit-id-conflict?
            (fails? #(d/transact! conn [{:db/id 999
                                         :account/email "alice@example.test"}]))
            vector-id-conflict?
            (fails? #(d/transact! conn [[:db/add 998 :account/email "alice@example.test"]]))
            missing-lookup?
            (fails? #(d/transact! conn [[:db/add 30 :account/friend
                                         [:account/email "missing@example.test"]]]))
            forward-lookup?
            (fails? #(d/transact! conn [[:db/add 30 :account/friend
                                         [:account/email "future@example.test"]]
                                        {:db/id 40 :account/email "future@example.test"}]))
            retracted-lookup?
            (fails? #(d/transact! conn [[:db/add 30 :account/friend
                                         [:account/email "local@example.test"]]]))]
        (check true explicit-collision?)
        (check true vector-collision-after-add?)
        (check true two-identities-conflict?)
        (check true explicit-id-conflict?)
        (check true vector-id-conflict?)
        (check true missing-lookup?)
        (check true forward-lookup?)
        (check true retracted-lookup?)
        (check before (rows @conn)))
      (finally (d/close conn)))
    ;; Reopen the persisted database, then verify the next implicit entity ID
    ;; was not consumed by failed transactions containing explicit ID 999.
    (with-open [conn (d/get-conn dir schema)]
      (let [persisted (rows @conn)
            report (d/transact! conn [{:account/email "charlie@example.test"
                                       :account/handle "charlie"
                                       :account/name "Charlie"}])
            all-rows (rows @conn)]
        (check [[10 "alice@example.test" "alice" "Alice By Lookup"]
                [20 "bob@example.test" "bob" "Bob"]
                [21 "d@example.test" "d" "D"]
                [22 "e@example.test" "e" "E"]
                [30 "holder@example.test" "holder" "Holder"]]
               persisted)
        (check [[10 "alice@example.test" "alice" "Alice By Lookup"]
                [20 "bob@example.test" "bob" "Bob"]
                [21 "d@example.test" "d" "D"]
                [22 "e@example.test" "e" "E"]
                [30 "holder@example.test" "holder" "Holder"]
                [31 "charlie@example.test" "charlie" "Charlie"]]
               all-rows)
        (println "PARITY-RESULT"
                 (pr-str {:persisted persisted
                          :after-retry all-rows
                          :friend (d/q '[:find ?friend . :where
                                         [?e :account/email "holder@example.test"]
                                         [?e :account/friend ?friend]] @conn)
                          :friends (vec (sort
                                         (d/q '[:find [?friend ...] :where
                                                [?e :account/email "holder@example.test"]
                                                [?e :account/friends ?friend]] @conn)))
                          :new-id (d/q '[:find ?e . :where
                                         [?e :account/email "charlie@example.test"]] @conn)}))))))
