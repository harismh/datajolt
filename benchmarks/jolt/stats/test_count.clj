(require '[clojure.edn :as edn]
         '[datalevin.jolt.stats-count :as stats-count])

(let [[fixture-path] *command-line-args*
      {:keys [queries]} (edn/read-string (slurp fixture-path))
      plans (mapv (fn [[id query]] [id (stats-count/plan query)]) queries)
      shapes (count (distinct (map second plans)))]
  (when-not (and (= 146 (count plans)) (every? (comp seq second) plans))
    (throw (ex-info "Unexpected original STATS plan inventory"
                    {:bindings (count plans) :shapes shapes})))
  (doseq [[id query] [[9001 '[:find ?id :where [?row :posts/Id ?id]]]
                      [9002 '[:find ?row :where [?row :posts/Id ?id]
                              [?owner :users/Id ?owner-id]]]]]
    (try
      (stats-count/plan query)
      (throw (ex-info "Count planner accepted an incomplete projected key" {:id id}))
      (catch clojure.lang.ExceptionInfo ex
        (when (= "Count planner accepted an incomplete projected key" (ex-message ex))
          (throw ex)))))
  (println "STATS-COUNT-PLAN-OK" {:bindings (count plans) :physical-plans shapes}))
