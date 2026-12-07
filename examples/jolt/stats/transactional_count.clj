(require '[datalevin.core :as d] '[clojure.java.io :as io])

(let [dir (first *command-line-args*)
      schema {:n {:db/valueType :db.type/long} :link {:db/valueType :db.type/ref}
              :flags {:db/valueType :db.type/long :db/cardinality :db.cardinality/many}}
      join '[:find ?e ?target :where [?e :link ?target] [?target :n ?value] [(>= ?value -5)]]
      distinct-entities '[:find ?e :where [?e :flags ?x]]
      empty-range '[:find ?e :where [?e :n ?x] [(< ?x -5)]]
      check (fn [db query expected]
              (assert (= expected (count (d/q query db)) (d/count-query query db))))]
  (with-open [conn (d/get-conn (str (io/file dir "indexed")) schema)]
    (d/transact! conn [{:db/id 0 :n -5} {:db/id 2 :n 2} {:db/id 8000000000 :n Long/MAX_VALUE}
                       {:db/id 11 :link 0 :flags [1 2]} {:db/id 12 :link 2}
                       {:db/id 13 :link 8000000000}])
    (let [old @conn]
      (check old join 3)
      (check old distinct-entities 1)
      (check old empty-range 0)
      (d/transact! conn [[:db/retract 12 :link 2]])
      (check old join 3)
      (check @conn join 2)
      (check (d/db-with @conn [[:db/retract 11 :link 0]]) join 1)))
  (with-open [conn (d/get-conn (str (io/file dir "indexed")))]
    (check @conn join 2))
  (when (seq (System/getenv "DATALEVIN_JOLT_COLUMN_IMPORTER"))
    (with-open [conn (d/get-conn (str (io/file dir "columns")) (dissoc schema :flags))]
      (binding [d/*transactional-column-fill* true]
        (d/fill-db @conn [(d/datom 1 :n -5) (d/datom 2 :link 1)]))
      (let [published @conn]
        (assert (= 1 (d/count-query join published)))
        (d/transact! conn [[:db/add 1 :n -6]])
        (assert (= 1 (d/count-query join published)))
        (assert (zero? (d/count-query join @conn)))))))
(println "TRANSACTIONAL-COUNT-OK")
