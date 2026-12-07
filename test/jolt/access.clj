(ns access
  (:require [datalevin.jolt.query :as q]))

(defn verify! [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Access fixture mismatch" {:expected expected :actual actual}))))

(defn snapshot [entities]
  {:entities entities :ave (q/index-entities entities)})

(defn skewed-join! []
  (let [size 512
        selected 377
        entities (into {} (map (fn [eid]
                                 [eid {:label #{eid}
                                       :cohort #{(if (= selected eid) :rare :common)}}]))
                       (range 1 (inc size)))
        db (snapshot entities)
        broad-first '[:find ?entity ?label
                      :where [?entity :label ?label] [?entity :cohort :rare]]
        rare-first '[:find ?entity ?label
                     :where [?entity :cohort :rare] [?entity :label ?label]]
        original-facts q/facts
        accesses (atom [])
        record-facts (fn [db e a v]
                       (let [matched (vec (original-facts db e a v))]
                         (swap! accesses conj [[e a v] (count matched)])
                         matched))]
    (verify! size (count (original-facts db nil :label nil)))
    (doseq [query [broad-first rare-first]]
      (reset! accesses [])
      (with-redefs [q/facts record-facts]
        (verify! #{[selected selected]} (q/execute query db [])))
      (verify! [[[nil :cohort :rare] 1] [[selected :label nil] 1]] @accesses))
    (prn {:broad-first-candidates size :indexed-candidates (reduce + (map second @accesses))})))

(defn pattern-coverage! []
  (let [entities {1 {:self #{1 2} :flag #{false} :label #{:label}}
                  2 {:self #{1} :label #{:other}}
                  3 {:self #{3} :label #{:third}}}
        db (snapshot entities)]
    (verify! #{[1] [3]}
             (q/execute '[:find ?e :where [?e :label _] [?e :self ?e]] db []))
    (verify! #{[1]}
             (q/execute '[:find ?e :in $ ?value :where [?e _ ?value] [?e :flag false]] db [false]))
    (verify! #{[1 :label]}
             (q/execute '[:find ?e ?a :where [?e ?a ?a]] db []))
    (verify! #{[1] [2] [3]}
             (q/execute '[:find ?e :where [?e]] db []))))

(defn index-changes! []
  (let [before (snapshot {1 {:label #{:old}}})
        changes [{:e 1 :a :label :v :old :added false}
                 {:e 1 :a :label :v :old :added false}
                 {:e 2 :a :label :v :new :added true}
                 {:e 2 :a :label :v :new :added true}]
        entities {2 {:label #{:new}}}
        rebuilt (snapshot entities)
        updated {:entities entities :ave (reduce q/index-change (:ave before) changes)}]
    (verify! (:ave rebuilt) (:ave updated))
    (verify! (meta (:ave rebuilt)) (meta (:ave updated)))
    (verify! #{[2 :new]}
             (q/execute '[:find ?e ?v :where [?e :label ?v] [?e]] updated []))))

(defn unsupported-clause! []
  (doseq [query ['[:find ?e :where [?e :missing 0] [(unknown ?e)]]
                 '[:find ?e :where [?e :missing 0] [(foreign/= ?e 2)]]]]
    (let [message (try
                    (q/execute query (snapshot {}) [])
                    (catch Exception ex (ex-message ex)))]
      (verify! "Unsupported Jolt query predicate" message))))

(defn unbound-predicate! []
  (let [message (try
                  (q/execute '[:find ?e :where [?e :missing 0] [(> ?unknown 2)]] (snapshot {}) [])
                  (catch Exception ex (ex-message ex)))]
    (verify! "Unsupported Jolt query unbound predicate variable" message)))


(skewed-join!)
(pattern-coverage!)
(index-changes!)
(unsupported-clause!)
(unbound-predicate!)
