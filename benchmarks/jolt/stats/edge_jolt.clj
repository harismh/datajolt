(require '[datalevin.core :as d] '[datalevin.jolt.columns :as columns])
(load-file (System/getenv "STATS_EDGE_CASES"))
(let [n (parse-long (System/getenv "STATS_EDGE_N"))
      db (columns/open-db (System/getenv "STATS_EDGE_SNAPSHOT"))]
  (with-open [opened db]
    (when (= n 216)
      (let [vars (mapv #(symbol (str "?row" %)) (range 9))
            joins (mapv #(vector % :badges/UserId '?shared) vars)
            q (fn [subject-vars clauses] (vec (concat [:find] subject-vars [:where] clauses)))
            huge (q vars joins)
            empty-component (q (conj vars '?none) (conj joins '[?none :postLinks/Id ?id]))
            unmatched-key (q (conj vars '?shared) (conj joins '[?shared :users/Id ?id]))]
        ;; 216^9 dangling-key assignments overflow, but none have a target user.
        ;; The one existing-key assignment survives the joined existence check.
        (assert (= 1 (d/count-query unmatched-key db)))
        (assert (zero? (d/count-query empty-component db)))
        (assert (try (d/count-query huge db) false
                     (catch Exception e (= "Count query exceeds signed 64-bit range" (ex-message e)))))))
    (doseq [[q expected] (stats-edge-cases/cases n)]
      (if (= :incomplete-projection expected)
        (assert (try (d/count-query q db) false (catch Exception _ true)))
        (let [actual (d/count-query q db)]
          (when-not (= expected actual)
            (throw (ex-info "Incorrect edge cardinality" {:query q :expected expected :result actual})))))))
  (assert (try (d/count-query stats-edge-cases/shared db) false (catch Exception _ true)))
  (println "STATS-EDGE-JOLT-PASSED" n))
