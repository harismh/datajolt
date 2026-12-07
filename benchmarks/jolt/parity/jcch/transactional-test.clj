(require '[datalevin.core :as d])

(def schema
  {:item/id {:db/valueType :db.type/long :db/unique :db.unique/value}
   :item/order {:db/valueType :db.type/ref}
   :item/line {:db/valueType :db.type/long}
   :item/key {:db/valueType :db.type/tuple
              :db/tupleAttrs [:item/order :item/line]
              :db/unique :db.unique/value}})

(let [[path] *command-line-args*
      initial (d/empty-db path schema)
      conn (d/get-conn path)
      as-datoms (fn [rows] (mapv #(apply d/datom %) rows))
      correct [[20 :item/id 100] [20 :item/order 10] [20 :item/line 1] [20 :item/key [10 1]]
               [30 :item/id 200] [30 :item/order 10] [30 :item/line 2] [30 :item/key [10 2]]]]
  (try
    (binding [d/*transactional-column-fill* true]
      (doseq [bad [(assoc-in correct [3 2] [10 2])
                   (assoc-in correct [4 2] 100)
                   (assoc-in (assoc-in correct [6 2] 1) [7 2] [10 1])
                   (subvec correct 0 7)]]
        (let [rejected (try (d/fill-db initial (as-datoms bad)) false (catch Exception _ true))]
          (assert rejected)
          (assert (zero? (:revision (d/db conn))))))
      (d/fill-db initial (as-datoms correct)))
    (let [old (d/db conn)]
      (assert (= 20 (d/entid old [:item/key [10 1]])))
      (assert (= 20 (d/entid old [:item/id 100])))
      (assert (= [10 1] (:item/key (d/entity old 20))))
      (assert (= #{[20 [10 1]] [30 [10 2]]}
                 (d/q '[:find ?e ?key :where [?e :item/key ?key]] old)))
      (let [conflicting (try
                          (d/transact! conn [[:db/add 20 :item/line 2]])
                          false
                          (catch Exception _ true))]
        (assert conflicting)
        (assert (= 1 (:revision (d/db conn)))))
      (d/transact! conn [[:db/add 20 :item/line 3]])
      (let [latest (d/db conn)]
        (assert (= [10 3] (:item/key (d/entity latest 20))))
        (assert (= 20 (d/entid latest [:item/key [10 3]])))
        (assert (nil? (d/entid latest [:item/key [10 1]])))
        (assert (= 20 (d/entid old [:item/key [10 1]])))))
    (finally
      (d/close conn)
      (d/close-db initial)))
  (let [conn (d/get-conn path)]
    (try
      (assert (= [10 3] (:item/key (d/entity (d/db conn) 20))))
      (finally (d/close conn)))))
(println "TRANSACTIONAL-ANALYTICAL-KEYS-VERIFIED")
