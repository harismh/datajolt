(require '[datalevin.core :as d])

(defn throws? [f]
  (try (f) false (catch Throwable _ true)))

(let [path (or (first *command-line-args*) (System/getenv "JOLT_TYPED_DB"))
      shape {:price {:db/valueType :db.type/double}
             :key {:db/valueType :db.type/string :db/unique :db.unique/value}
             :payload {:db/valueType :db.type/string :db/noindex true}}
      lookup '[:find ?v :where [?e :payload ?v] [?e :key "item"]]
      price-get '[:find ?n . :where [1 :price ?n]]
      check (fn [db]
              (assert (= #{["second"]} (d/q lookup db)))
              (assert (= [##-Inf -3.5 0.0 2.0 ##Inf] (mapv :v (d/datoms db :ave :price))))
              (assert (= [-3.5 0.0 2.0] (mapv :v (d/index-range db :price -3.5 2))))
              (assert (= 0 (Double/doubleToLongBits (double (d/q price-get db)))))
              (assert (= 7 (d/count-datoms db nil nil nil)))
              (assert (= #{:price :key} (set (map :a (d/datoms db :ave)))))
              (assert (throws? #(d/q '[:find ?e :where [?e :payload "second"]] db)))
              (assert (throws? #(d/index-range db :payload nil nil)))
              (assert (throws? #(d/count-datoms db nil :payload nil)))
              (assert (= [[2.0]] (vec (d/q '[:find ?n :where [4 :price ?v]
                                                     [(/ (* (+ ?v 2) (- ?v 1)) 2) ?n]] db)))))]
  (with-open [conn (d/create-conn path shape)]
    (d/transact! conn [{:db/id 1 :key "item" :price -0.0 :payload "first"}
                       {:db/id 2 :price ##-Inf} {:db/id 3 :price -3.5}
                       {:db/id 4 :price 2} {:db/id 5 :price ##Inf}])
    (assert (throws? #(d/transact! conn [{:key "item" :payload "would upsert"}])))
    (assert (throws? #(d/transact! conn [[:db/add 1 :payload "rollback"] [:db/add 1 :price ##NaN]])))
    (assert (= #{["first"]} (d/q lookup @conn)))
    (d/transact! conn [[:db/add [:key "item"] :payload "second"]])
    (check @conn))
  (with-open [conn (d/get-conn path)] (check @conn))
  (println "SCHEMA-TYPES-PASSED"))
