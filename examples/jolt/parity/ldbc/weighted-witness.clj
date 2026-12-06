(require '[datalevin.core :as d]
         '[datalevin.jolt.query.interaction :as interaction]
         '[datalevin.jolt.query.interaction-score :as score])

(def rules
  '[[(edge-value ?left ?right ?edge ?weight)
     [?edge :event/by ?left] [?edge :event/link ?parent]
     [?parent :event/class-a _] [?parent :event/by ?right]
     [(ground 0.75) ?weight]]
    [(edge-value ?left ?right ?edge ?weight)
     [?edge :event/by ?right] [?edge :event/link ?parent]
     [?parent :event/class-a _] [?parent :event/by ?left]
     [(ground 0.75) ?weight]]
    [(edge-value ?left ?right ?edge ?weight)
     [?edge :event/by ?left] [?edge :event/link ?parent]
     [?parent :event/class-b _] [?parent :event/by ?right]
     [(ground 0.125) ?weight]]])

(def edge-query
  '[:find ?e ?weight :in $ % ?left ?right
    :where (edge-value ?left ?right ?e ?weight)])

(def gated-edges
  '[:find ?e ?weight :in $ % ?left ?right
    :where
    (or-join [?left ?right ?e ?weight]
      (edge-value ?left ?right ?e ?weight)
      (edge-value ?right ?left ?e ?weight))
    [?gate :gate/left ?left]
    [?gate :gate/right ?right]])

(def score-query
  '[:find ?person (sum ?amount) :with ?entry
    :in $ ?start [?person ...]
    :where
    (or-join [?start ?person ?entry ?amount]
      (and [(ground :baseline) ?entry] [(ground 0) ?amount])
      (and [?entry :event/by ?person]
           [?entry :event/class-a _]
           (or-join [?entry ?start ?amount]
             [(ground -3) ?amount]
             (and [?entry :event/tag ?tag]
                  [?start :account/likes ?tag]
                  (not-join [?entry ?start ?tag]
                    [?entry :event/tag ?smaller]
                    [?start :account/likes ?smaller]
                    [(< ?smaller ?tag)])
                  [(ground 5) ?amount]))))])

(let [[path variant] *command-line-args*
      calls (atom {})
      original-edges interaction/execute
      original-score score/execute
      schema {:event/link (cond-> {:db/cardinality :db.cardinality/many}
                              (= variant "unindexed") (assoc :db/noindex true))
              :event/tag {:db/cardinality :db.cardinality/many}
              :account/likes {:db/cardinality :db.cardinality/many}}]
  (with-open [conn (d/create-conn path schema)]
    (d/transact! conn [{:db/id 1 :account/likes [25 30]}
                       {:db/id 10 :account/eligible true}
                       {:db/id 12 :account/eligible true}
                       {:db/id 1000 :gate/left 10 :gate/right 11}
                       {:db/id 1001 :gate/left 11 :gate/right 13}
                       {:db/id 100 :event/by 10 :event/link [200 201]}
                       {:db/id 101 :event/by 11 :event/link [210]}
                       {:db/id 200 :event/by 11 :event/class-a true :event/class-b true
                        :event/tag [25 30 35]}
                       {:db/id 201 :event/by 11 :event/class-a true :event/tag [35]}
                       {:db/id 210 :event/by 10 :event/class-a true :event/tag [25]}
                       {:db/id 220 :event/by 12 :event/class-b true :event/tag [25 30]}])
    (d/with-db conn
      (fn [db]
        (let [raw-edges (fn [a b] (d/q edge-query db rules a b))
              raw-score (fn [p] (set (d/q score-query db p [10 11 12 13])))
              baseline (with-redefs [interaction/compile-program (constantly nil)
                                     score/compile-plan (constantly nil)]
                         [(raw-edges 10 11) (raw-edges 10 13) (raw-score 1) (raw-score 13)])
              optimized (with-redefs [interaction/execute
                                       (fn [& args] (swap! calls update :edge (fnil inc 0))
                                         (apply original-edges args))
                                      score/execute
                                       (fn [& args] (swap! calls update :score (fnil inc 0))
                                         (apply original-score args))]
                          [(raw-edges 10 11) (raw-edges 10 13) (raw-score 1) (raw-score 13)])]
          (assert (= [#{[100 0.75] [100 0.125] [101 0.75]} #{}
                      #{[10 2] [11 -1] [12 0] [13 0]}
                      #{[10 -3] [11 -6] [12 0] [13 0]}]
                     baseline optimized))
          (assert (and (pos? (:edge @calls)) (pos? (:score @calls))))
          (let [triggered (atom 0)]
            (with-redefs [interaction/execute (fn [& args]
                                               (swap! triggered inc)
                                               (apply original-edges args))]
              (assert (empty? (d/q gated-edges db rules 10 13)))
              (assert (zero? @triggered))
              (assert (= #{[100 0.75] [100 0.125] [101 0.75]}
                         (d/q gated-edges db rules 10 11)))
              (assert (= 2 @triggered))))
          (let [checked (atom [])
                filtered (conj score-query '[?person :account/eligible true])
                bound-output (conj score-query '[?entry :event/class-b _])]
            (with-redefs [score/execute (fn [plan row probe]
                                         (swap! checked conj (row (:person plan)))
                                         (original-score plan row probe))]
              (assert (= #{[10 2] [12 0]} (set (d/q filtered db 1 [10 11 12 13]))))
              (assert (= #{10 12} (set @checked)))
              ;; If a following pattern depends on the emitted entity, the
              ;; contribution has to supply that input before it can run.
              (assert (= #{[11 2]} (set (d/q bound-output db 1 [10 11 12 13]))))))
          (prn {:weighted-witness :passed :calls @calls :results optimized}))))))
