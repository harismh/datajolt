(require '[datalevin.core :as d])

(def schema
  {:node/key {:db/valueType :db.type/long :db/unique :db.unique/identity}
   :node/seen {:db/valueType :db.type/instant}
   :node/edge {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}})
(def date #inst "2025-02-03T14:32:20.125Z")

(defn check [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Loader API mismatch" {:expected expected :actual actual}))))

(defn base [db]
  (set (map (juxt :e :a :v) (d/datoms db :eav))))

(let [test-datom (d/datom 0 :node/key -2 8 false)]
  (check true (d/datom? test-datom))
  (check [0 :node/key -2 8 false] (mapv #(nth test-datom %) (range 5)))
  (check [0 :node/key -2] ((juxt d/datom-e d/datom-a d/datom-v) test-datom)))

(let [first-batch [(d/datom 0 :node/key 0)
                   (d/datom 0 :node/edge 0)
                   (d/datom 0 :node/edge 3)
                   (d/datom 0 :node/seen date)]
      root (System/getenv "JOLT_LOADER_TEST_DB")
      expected #{[0 :node/key 0] [0 :node/edge 0]
                 [0 :node/edge 3] [0 :node/seen date]}
      revised (conj (disj expected [0 :node/edge 3]) [0 :node/edge 9])
      options {:background-sampling? false :closed-schema? true :kv-opts {:mapsize 32}}]
  (with-open [conn (d/conn-from-datoms first-batch root schema options)]
    (let [original @conn]
      (check schema (select-keys (d/schema conn) (keys schema)))
      (check false (:background-sampling? (d/opts conn)))
      (check expected (base original))
      (check 2 (d/count-datoms original 0 :node/edge nil))
      (check #{[0]} (d/q '[:find ?e :in $ ?value :where [?e :node/edge ?value]] original 0))
      (check [date] (mapv :v (d/index-range original :node/seen date date)))
      (check revised
             (base (d/fill-db @conn [(d/datom 0 :node/edge 3 9 false)
                                     (d/datom 0 :node/edge 9)])))
      (check revised (base @conn))
      (check expected (base original))
      (check true
             (try (d/fill-db @conn (concat [(d/datom 0 :node/edge 99)] (lazy-seq (throw (ex-info "bad tail" {})))))
                  false
                  (catch Exception ex (= "bad tail" (ex-message ex)))))
      (check revised (base @conn))))
  (with-open [conn (d/get-conn root)]
    (check revised (base @conn))
    (check false (:background-sampling? (d/opts conn))))
  (let [db (d/init-db first-batch nil schema {:wal? false :kv-opts {:inmemory? true :wal? false}})
        branch (d/db-with db [{:db/id 0 :node/edge 19}])]
    (try
      (check expected (base db))
      (check (conj expected [0 :node/edge 19]) (base branch))
      (d/analyze branch)
      (finally (d/close-db db))))
  (with-open [empty (d/create-conn)
              separate (d/create-conn nil schema)]
    (check 0 (d/count-datoms @empty nil nil nil))
    (d/transact! separate [{:db/id 0 :node/key 0}])
    (check 0 (d/count-datoms @empty nil nil nil))
    (check 1 (d/count-datoms @separate nil nil nil)))
  (with-open [conn (d/create-conn nil schema {:wal? true})]
    (d/transact! conn [{:db/id 1 :node/key 7}])
    (check true (:wal? (d/opts conn)))
    (check #{[1 :node/key 7]} (base @conn)))
  (doseq [[options expected-error]
          [[{:kv-opts {:mapsize 0}} "Unsupported database options"]
           [{:kv-opts {:wal? nil}} "Invalid journal options"]
           [{:background-sampling? true} "Unsupported database options"]
           [{:something/new true} "Unsupported database options"]]]
    (check expected-error
           (try (with-open [_ (d/create-conn nil schema options)] nil)
                (catch Exception ex (ex-message ex))))))
(with-open [conn (d/create-conn nil schema)]
  (let [first-report (d/transact! conn [{:db/id "person" :node/key 1 :node/edge "friend"}
                                      [:db/add "friend" :node/key 2]])
        next-report (d/transact! conn [[:db/add "person" :node/key 3]])
        inferred (d/transact! conn [{:db/add 10 :node/key 4}])]
    (check {"person" 1 "friend" 2 :db/current-tx 2} (:tempids first-report))
    (check {"person" 3 :db/current-tx 3} (:tempids next-report))
    (check {:db/current-tx 4} (:tempids inferred))
    (check [4 :db/add 10 4 true] (mapv #(nth (first (:tx-data inferred)) %) (range 5)))
    (check [10] (mapv :v (d/datoms @conn :ave :db/add)))
    (check :done (d/analyze @conn))))
(with-open [conn (d/create-conn nil schema)]
  (d/transact! conn [{:db/id 0 :node/key 0 :node/edge [0 2]}
                     {:db/id 2 :node/key 2 :node/edge [0 123]}])
  (let [r (d/transact! conn [[:db.fn/retractEntity 0]])]
    (check {[0 :node/key 0 false] 1 [0 :node/edge 0 false] 2
            [0 :node/edge 2 false] 1 [2 :node/edge 0 false] 1}
           (frequencies (map (juxt :e :a :v :added) (:tx-data r))))
    (check #{[2 :node/key 2] [2 :node/edge 123]} (base @conn))
    (check [] (:tx-data (d/transact! conn [[:db.fn/retractEntity 900]])))
    (d/transact! conn [[:db/retractEntity [:node/key 2]]])
    (check #{} (base @conn))
    (check {"new" 3 :db/current-tx 6}
           (:tempids (d/transact! conn [[:db/add "new" :node/key 3]])))))
(let [ordered-schema {:name {:db/valueType :db.type/string}
                      :follows {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}}]
  (with-open [conn (d/create-conn nil ordered-schema)]
    (d/transact! conn [{:name "a" :follows 3} {:name "b" :follows 4}
                       {:db/id 9 :name "c"} {:name "d"}])
    (check #{[1 :name "a"] [1 :follows 3] [2 :name "b"] [2 :follows 4]
             [9 :name "c"] [10 :name "d"]}
           (base @conn)))
  (with-open [conn (d/create-conn nil ordered-schema)]
    (let [r (d/transact! conn [{:name "a" :follows ["a" "b"]} {:db/id 9 :name "e"}
                              {:db/id "a" :name "f"} {:db/id "b" :name "g"} {:name "h"}])]
      (check {"a" 2 "b" 3 :db/current-tx 2} (:tempids r))
      (check #{[1 :name "a"] [1 :follows 2] [1 :follows 3] [2 :name "f"]
               [3 :name "g"] [9 :name "e"] [10 :name "h"]}
             (base @conn)))))
(with-open [conn (d/create-conn nil schema)]
  (d/transact! conn [{:db/id 1 :node/key 1 :node/edge 2}
                     {:db/id 2 :node/key 2}
                     {:db/id 3 :node/key 3}])
  (d/transact! conn [[:db/retract 1 :node/edge 2] [:db/add 1 :node/edge 3]
                     [:db/add 3 :node/edge 2] [:db/retractEntity 2]])
  (check #{[1 :node/key 1] [1 :node/edge 3] [3 :node/key 3]} (base @conn)))
(println "JOLT-LOADER-API-OK")
