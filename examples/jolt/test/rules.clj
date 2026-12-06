(require '[datalevin.core :as d])

(def schema {:edge {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
             :name {:db/valueType :db.type/string}})
(def rules '[[(tc ?a ?b) [?a :edge ?b]]
             [(tc ?a ?b) [?a :edge ?z] (tc ?z ?b)]
             [(common ?a ?b) (tc ?a ?x) (tc ?b ?x)]])

(let [[dir] *command-line-args*]
  (with-open [conn (d/create-conn dir schema)]
    (d/transact! conn [{:db/id 1 :name "auto" :edge [2]}
                       {:db/id 2 :name "two" :edge [3]}
                       {:db/id 3 :name "three" :edge [1]}])
    (let [db (d/db conn)
          plain (d/q '[:find ?e :where [?e :name "auto"]] db)
          tc (d/q '[:find ?a ?b :in $ % :where (tc ?a ?b)] db rules)
          from-one (d/q '[:find ?b :in $ % ?bound :where (tc ?bound ?b)] db rules 1)
          absent (d/q '[:find ?b :in $ % ?bound :where (tc ?bound ?b)] db rules 99)
          nonlinear (d/q '[:find ?a ?b :in $ % :where (common ?a ?b)] db rules)]
      (when-not (= #{[1]} plain)
        (throw (ex-info "Plain query regressed with rule support" {:actual plain})))
      (when-not (= (set (for [a [1 2 3] b [1 2 3]] [a b])) tc)
        (throw (ex-info "Transitive closure mismatch" {:actual tc})))
      (when-not (= #{[1] [2] [3]} from-one)
        (throw (ex-info "Bound transitive closure mismatch" {:actual from-one})))
      (when-not (= #{} absent)
        (throw (ex-info "Empty bound rule result mismatch" {:actual absent})))
      (when-not (= (set (for [a [1 2 3] b [1 2 3]] [a b])) nonlinear)
        (throw (ex-info "Nonlinear rule result mismatch" {:actual nonlinear})))
      (prn {:plain plain :tc-count (count tc) :from-one from-one
            :absent absent :nonlinear-count (count nonlinear)}))))
