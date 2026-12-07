(require '[datalevin.core :as d]
         '[datalevin.jolt.posting-join :as posting]
         '[datalevin.parser :as parser])

(def schema
  {:event/owner {:db/valueType :db.type/ref}
   :event/site {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
   :event/id {:db/valueType :db.type/long}
   :event/score {:db/valueType :db.type/long}})

(def matching
  '[:find ?id ?site ?bucket
    :in $ ?owner ?left ?right
    :where
    [?event :event/owner ?owner]
    [?event :event/site ?site]
    (or-join [?site ?left ?right ?bucket]
             (and [(= ?site ?left)] [(ground :selected) ?bucket])
             (and [(= ?right ?site)] [(ground :selected) ?bucket]))
    [?event :event/id ?id]
    :order-by [?id :asc ?site :asc]])

(defn event [entity id owner score sites]
  (into [[entity :event/id id] [entity :event/owner owner] [entity :event/score score]]
        (map (fn [site] [entity :event/site site])) sites))

(defn dataset []
  (concat (event 1 101 100 5 [20 30])
          (event 2 102 100 5 [20])
          (event 3 103 100 1 [])
          (event 4 104 100 1 [40])
          (event 5 105 200 5 [20])
          (mapcat (fn [eid] [[eid :event/owner 200] [eid :event/site 20]]) (range 5000 13200))))

(defn verify [db form args expected used?]
  (let [calls (volatile! [])
        make-reader posting/finite-reader
        actual (with-redefs [posting/finite-reader
                             (fn [txn schema]
                               (let [read (make-reader txn schema)]
                                 (fn [& request]
                                   (let [matches (apply read request)]
                                     (vswap! calls conj (some? matches))
                                     matches))))]
                 (apply d/q form db args))
        ordinary (with-redefs [posting/finite-reader (constantly nil)]
                   (apply d/q form db args))]
    (assert (= expected ordinary actual) (pr-str [args expected ordinary actual]))
    (assert (= (mapv #(mapv type %) ordinary) (mapv #(mapv type %) actual)))
    (assert (= used? (boolean (some true? @calls))) (pr-str [args @calls]))))

(let [[dir] *command-line-args*
      initial (d/empty-db dir schema)
      form (parser/query->map matching)
      totals (assoc form :find '[?bucket (count ?score) (sum ?score)]
                    :with '[?event] :order-by '[?bucket :asc]
                    :where (conj (:where form) '[?event :event/score ?score]))
      mixed (update form :where assoc 2
                    '(or-join [?site ?left ?right ?bucket]
                              (and [(= ?site ?left)] [(ground :selected) ?bucket])
                              (and [(not= ?right ?site)] [(ground :selected) ?bucket])))
      expected [[101 20 :selected] [101 30 :selected] [102 20 :selected]]]
  (binding [d/*sparse-fill* true]
    (d/fill-db initial (map #(apply d/datom %) (dataset))))
  (d/close-db initial)
  (with-open [conn (d/get-conn dir)
              peer (d/get-conn dir)]
    (let [old (d/db conn)]
      (d/with-db conn
        (fn [pinned]
          (verify pinned matching [100 20 30] expected true)
          (verify pinned matching [100 20N 20] [[101 20 :selected] [102 20 :selected]] true)
          (verify pinned matching [100 20.0 20] [[101 20 :selected] [102 20 :selected]] false)
          (verify pinned matching [100 90 91] #{} true)
          (verify pinned matching [200 20 30] [[105 20 :selected]] false)
          (verify pinned totals [100 20 30] [[:selected 2 10]] true)
          (verify pinned mixed [100 20 30] [[101 20 :selected] [102 20 :selected] [104 40 :selected]] false)
          (d/transact! peer [[:db/add 4 :event/site 30]])
          (verify pinned matching [100 20 30] expected true)))
      (d/transact! conn [[:db/add 3 :event/site 30]])
      (verify old matching [100 20 30] expected false)
      (verify (d/db conn) matching [100 20 30]
              (into expected [[103 30 :selected] [104 30 :selected]]) true)))
  (println "FINITE-GRAPH-VERIFIED"))
