(require '[clojure.edn :as edn])
(let [[jvm & native] (map #(edn/read-string (slurp %)) *command-line-args*)]
  (assert (= 4 (count native)))
  (doseq [rows native]
    (assert (= (mapv #(select-keys % [:input :result :trace?]) jvm)
               (mapv #(select-keys % [:input :result :trace?]) rows)))
    (let [traced (filter :trace? rows)
          count-db (reduce + (map #(get-in % [:events [:wire :db] 0] 0) traced))
          count-all (reduce + (for [x traced [k [n _]] (:events x) :when (vector? k)] n))]
      (prn {:traced-count (count traced) :traced-total-ms (reduce + (map :ms traced))
            :untraced-ms (mapv :ms (remove :trace? rows))
            :db-requests count-db :all-requests count-all})))
  (prn :complete-cross-engine-results-compared (* (count jvm) (count native))))
