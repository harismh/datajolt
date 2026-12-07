(require '[datalevin.core :as d]
         '[datalevin.jolt.query :as query]
         '[datalevin.parser :as parser])

(def ref-type {:db/valueType :db.type/ref})
(def schema
  {:project/key {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :membership/project ref-type
   :membership/member ref-type
   :member/alternate ref-type
   :event/owner (assoc ref-type :db/cardinality :db.cardinality/many)
   :event/time {:db/valueType :db.type/instant :db/cardinality :db.cardinality/many}
   :event/id {:db/valueType :db.type/long}
   :event/status {:db/valueType :db.type/keyword}})

(def start #inst "2020-01-01T00:00:00Z")
(def tied #inst "2020-01-02T00:00:00Z")
(def recent #inst "2020-01-03T00:00:00Z")
(def end #inst "2020-01-04T00:00:00Z")
(def noise #inst "2020-01-05T00:00:00Z")
(def later #inst "2020-01-06T00:00:00Z")

(def ordered
  '[:find ?id ?time ?status
    :in $ ?project-key ?end
    :where
    [?project :project/key ?project-key]
    (or-join [?project ?member]
             (and [?link :membership/project ?project]
                  [?link :membership/member ?member])
             [?member :member/alternate ?project])
    [?event :event/owner ?member]
    [?event :event/time ?time]
    [(<= #inst "2020-01-01T00:00:00Z" ?time)]
    [(< ?time ?end)]
    [?event :event/id ?id]
    [?event :event/status ?status]
    :order-by [1 :desc 0 :asc]
    :limit 2])

(defn event [entity id owner time status]
  (cond-> [[entity :event/id id] [entity :event/owner owner] [entity :event/time time]]
    status (conj [entity :event/status status])))

(defn events []
  (concat [[1 :project/key "shared"] [2 :project/key "rare"] [3 :project/key "wide"]
           [8 :membership/project 1] [8 :membership/member 10]
           [9 :membership/project 1] [9 :membership/member 10]
           [10 :member/alternate 1] [11 :member/alternate 1] [12 :member/alternate 2]
           [102 :event/owner 11] [102 :event/time start]]
          (event 101 9 10 tied :ready)
          (event 102 2 10 tied :ready)
          (event 103 1 11 tied :ready)
          (event 104 0 11 recent nil)
          (event 105 3 11 end :ready)
          (event 106 1 11 tied :ready)
          (event 107 8 12 start :ready)
          (event 108 7 9000 start :ready)
          (for [entity (range 9000 13100)] [entity :member/alternate 3])
          (mapcat (fn [entity] [[entity :event/owner 20] [entity :event/time noise]])
                  (range 20000 24100))))

(defn ordinary [db form input upper]
  (binding [query/*access-methods* #{}] (d/q form db input upper)))

(defn verify [db form input upper expected use-ordered?]
  (let [plans (volatile! [])
        actual (binding [query/*access-observer* #(vswap! plans conj %)] (d/q form db input upper))]
    (assert (= expected actual (ordinary db form input upper)) (pr-str [input expected actual]))
    (assert (= use-ordered? (boolean (some :graph-join @plans))) (pr-str [input @plans]))
    (when use-ordered?
      (assert (< (:visited (first @plans)) 20) (pr-str @plans)))))

(defn verify-materialized [dir]
  (let [form '[:find ?score
               :where [?project :project/key "shared"] [?member :member/alternate ?project]
               [?event :event/owner ?member] [?event :event/id ?score] [(< ?score 100)]
               :order-by [?score :desc] :limit 1]]
    (with-open [conn (d/get-conn dir schema)]
      (d/transact! conn [[:db/add 1 :project/key "shared"] [:db/add 2 :member/alternate 1]
                         [:db/add 3 :event/owner 2] [:db/add 3 :event/id 7]])
      (let [db (d/db conn)
            plans (volatile! [])]
        (assert (:graph-join (query/access-plan form [])))
        (assert (:access-path-selected? (d/explain {} form db)))
        (binding [query/*access-observer* #(vswap! plans conj %)]
          (assert (= [[7]] (d/q form db))))
        (assert (= [[:ave nil]] (mapv (juxt :method :graph-join) @plans)))))))

(let [[dir] *command-line-args*
      initial (d/empty-db dir schema)
      form (parser/query->map ordered)
      expected [[1 tied :ready] [2 tied :ready]]]
  (binding [d/*sparse-fill* true]
    (d/fill-db initial (map #(apply d/datom %) (events))))
  (d/close-db initial)
  (with-open [conn (d/get-conn dir)
              peer (d/get-conn dir)]
    (let [old (d/db conn)]
      (d/with-db conn
        (fn [pinned]
          (verify pinned ordered "shared" end expected true)
          (verify pinned ordered "missing" end [] true)
          (let [ties (assoc form :order-by [1 :desc])
                with-witness (assoc form :with '[?event])]
            (verify pinned ties "shared" end (ordinary pinned ties "shared" end) false)
            (verify pinned with-witness "shared" end [[1 tied :ready] [1 tied :ready]] false))
          (doseq [[key upper row] [["rare" later [8 start :ready]] ["wide" end [7 start :ready]]]]
            (assert (:access-path-selected? (d/explain {} ordered pinned key upper)))
            (verify pinned ordered key upper [row] false))
          (d/transact! peer [[:db/retract 103 :event/status :ready]
                             [:db/retract 106 :event/status :ready]])
          (verify pinned ordered "shared" end expected true)))
      ;; Refresh the ordinary connection before reusing its older immutable view.
      (d/transact! conn [[:db/add 101 :event/status :changed]])
      (verify old ordered "shared" end expected false)
      (verify (d/db conn) ordered "shared" end [[2 tied :ready] [9 tied :changed]] true)))
  (verify-materialized (str dir "-materialized"))
  (println "ORDERED-GRAPH-VERIFIED"))
