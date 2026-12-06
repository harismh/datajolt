(require '[clojure.edn :as edn] '[clojure.java.io :as io] '[clojure.string :as str]
         '[openrulebench.runner :as runner])
(let [[jolt-dir jvm-dir output] *command-line-args*
      cases runner/all-benchmarks
      engines [jolt-dir jvm-dir]
      reports (mapv #(edn/read-string (slurp (io/file % "report.edn"))) engines)
      phases (mapv #(mapv edn/read-string (str/split-lines (slurp (io/file % "cases.ednl")))) engines)
      identity-of #(select-keys % [:benchmark :status :input-digest :base-fact-count :result-count])
      results (mapv :results reports)]
  (assert (= 42 (count cases) (count (distinct cases))))
  (doseq [r results]
    (assert (= cases (mapv :benchmark r)))
    (assert (every? #(and (= :ok (:status %)) (= :passed (get-in % [:correctness :status]))) r)))
  (doseq [runs phases]
    (assert (= (vec (concat cases cases)) (mapv :benchmark runs)))
    (assert (every? #(= :ok (:status %)) runs)))
  (assert (apply = (map #(mapv identity-of %) results)))
  (assert (apply = (map #(mapv identity-of %) phases)))
  (assert (= (mapv identity-of (first results)) (mapv identity-of (take 42 (first phases)))))
  (spit output (pr-str {:jolt "b7f66a7b901ce4c3e15ffc8b75ae9ba942060860"
                        :jvm "fc56446e29e0384e4ce5e373c29b6c524c263255"
                        :task-count (count cases) :phases-per-engine 84
                        :tasks (mapv (fn [j v]
                                       (assoc (identity-of j) :jolt-ms (:time-ms j) :jvm-ms (:time-ms v)))
                                     (first results) (second results))}))
  (println "OPENRULEBENCH-FULL-EXACT" (count cases) 84))
