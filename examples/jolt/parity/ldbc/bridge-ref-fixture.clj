(require '[datalevin.core :as d]
         '[datalevin.jolt.sparse :as sparse])

(def reference {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many})
(def schema {:bridge/member reference :bridge/author reference
             :bridge/forum reference :bridge/section reference
             :bridge/memo {:db/valueType :db.type/string}
             :bridge/label {:db/valueType :db.type/keyword}
             :bridge/when {:db/valueType :db.type/instant}
             :outside/text {:db/valueType :db.type/string}})

(def q '[:find ?left ?right ?group :in $ ?actor :where
         [?left :bridge/member ?actor] [?left :bridge/forum ?group]
         [?right :bridge/author ?actor] [?right :bridge/section ?group]])

(defn verify-properties [db expectations]
  ((ns-resolve 'datalevin.core 'with-snapshot-txn)
   db
   (fn [txn _]
     (let [projector ((sparse/current-ref-reader (:schema db)) :bridge/forum)]
       (doseq [[eid expected] expectations]
         (assert (= expected
                    (set (projector txn eid))
                    (set (get (sparse/read-entity txn eid Long/MAX_VALUE) :bridge/forum)))))))))

(let [[path] *command-line-args*
      expected #{[1 4 10] [2 4 10] [2 4 20] [2 5 20]}
      facts [[1 :bridge/member 100] [1 :bridge/forum 10]
             [1 :bridge/label :bridge/forum]
             [1 :outside/text "Mixes printed namespaces"]
             [2 :bridge/member 100] [2 :bridge/forum 10] [2 :bridge/forum 20]
             [2 :bridge/memo "Text with \"quotes\", \\ escapes and :bridge/forum #{999}"]
             [2 :bridge/when #inst "2013-02-12T03:17:44Z"]
             [3 :bridge/member 100] [3 :bridge/memo "Only text :bridge/forum #{10}"]
             [4 :bridge/author 100] [4 :bridge/section 10] [4 :bridge/section 20]
             [5 :bridge/author 100] [5 :bridge/section 20]
             [6 :bridge/author 100] [6 :bridge/memo "Only text :bridge/section #{10}"]
             [7 :bridge/member 101] [7 :bridge/forum 30]]
      initial (d/empty-db path schema)]
  (binding [d/*sparse-fill* true] (d/fill-db initial (map #(apply d/datom %) facts)))
  (d/close-db initial)
  (assert (nil? (sparse/current-ref-reader (assoc schema :fixture/opaque {:db/valueType :db.type/edn}))))
  (with-open [conn (d/get-conn path)
              peer (d/get-conn path)]
    (let [old (d/db conn)]
      (d/with-db conn
        (fn [pinned]
          (verify-properties pinned {1 #{10} 2 #{10 20} 3 #{} 9 #{}})
          (assert (= expected
                     (d/q q pinned 100)
                     (with-redefs [sparse/current-ref-reader (constantly nil)] (d/q q pinned 100))))
          (assert (empty? (d/q q pinned 101)))
          (d/transact! peer [[:db/retract 2 :bridge/forum 20]])
          (assert (= expected (d/q q pinned 100)))))
      (assert (= expected (d/q q old 100)))
      (d/with-db peer
        (fn [db]
          (verify-properties db {1 #{10} 2 #{10} 3 #{} 9 #{}})
          (assert (= #{[1 4 10] [2 4 10]} (d/q q db 100))))))
    (d/transact! peer [[:db/add 3 :outside/opaque {:bridge/forum #{10}
                                                :nested [:bridge/forum "Quoted #{20}"]}]])
    (d/with-db peer
      (fn [db]
        (assert (= :db.type/edn (get-in db [:schema :outside/opaque :db/valueType])))
        (assert (nil? (sparse/current-ref-reader (:schema db))))
        (assert (= #{[1 4 10] [2 4 10]} (d/q q db 100))))))
  (println "SPARSE-REF-PROJECTION-VERIFIED"))
