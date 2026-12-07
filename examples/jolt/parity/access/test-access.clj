(require '[datalevin.core :as d] '[datalevin.jolt.query :as q])

(def schema {:t {:db/valueType :db.type/string :db/fulltext true :db.fulltext/autoDomain true}
             :sort {:db/valueType :db.type/long}
             :v {:db/valueType :db.type/vec}})
(def options {:vector-opts {:dimensions 2 :metric-type :euclidean}})
(def search '[:find ?e ?s
              :where [(fulltext $ :t "alpha" {:top 10 :display :refs+scores}) [[?e _ _ ?s]]]
              :order-by [?s :desc ?e :asc] :limit 10])
(def ties '[:find ?e ?rank :where [?e :sort ?rank]
            :order-by [?rank :desc ?e :asc] :limit 2])
(def filtered '[:find ?e ?s :in $ ?opts
                :where [(fulltext $ :t "alpha" ?opts) [[?e _ _ ?s]]]
                :order-by [?s :desc ?e :asc] :limit 2])

(let [path (str (System/getenv "DATALEVIN_ACCESS_TEST_ROOT") "/db")]
  (let [conn (d/create-conn path schema options)]
    (try
      (d/transact! conn [{:db/id 10 :t "alpha beta" :sort 9 :v [0.0 0.0]}
                         {:db/id 1 :t "beta" :sort 9}
                         {:db/id 20 :t "alpha alpha" :sort 9}
                         {:db/id 2 :t "alpha" :sort 8}])
      (assert (= [[1 9] [10 9]] (d/q ties (d/db conn))))
      (let [old (d/db conn)
            prior (d/q search old)
            seen (volatile! [])
            filter (fn [[e _ _]] (vswap! seen conj e) (odd? (quot e 10)))
            request {:top 4 :display :refs+scores :doc-filter filter}
            conventional (binding [q/*access-methods* #{}] (d/q filtered old request))
            conventional-order @seen
            _ (vreset! seen [])
            adaptive (d/q filtered old request)]
        (assert (= conventional adaptive))
        (assert (= @seen (vec (take (count @seen) conventional-order))))
        (let [failed? (try
                        (d/transact! conn [[:db/add 10 :t "beta"] [:db/add 20 :v [1.0]]])
                        false
                        (catch Exception _ true))]
          (assert failed?)
          (assert (= prior (d/q search (d/db conn)))))
        (let [changed (d/db-with old [[:db/add 10 :t "beta"]])
              report (d/transact! conn [[:db/add 10 :t "beta"]])]
          (assert (= prior (d/q search (:db-before report)) (d/q search old)))
          (assert (= (d/q search changed) (d/q search (d/db conn))))
          (assert (= #{2 20} (set (map first (d/q search (d/db conn)))))))
        (d/close conn)
        (assert (= prior (d/q search old))))
      (finally (when-not (d/closed? conn) (d/close conn)))))
  (let [conn (d/get-conn path)]
    (try
      (assert (= [[1 9] [10 9]] (d/q ties (d/db conn))))
      (assert (= #{2 20} (set (map first (d/q search (d/db conn))))))
      (finally (d/close conn)))))
(println "ACCESS-SNAPSHOTS-VERIFIED")
