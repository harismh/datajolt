(require '[clojure.edn :as edn])
(doseq [[group expected] [["default" 4] ["differential" 21]]]
  (let [read-results (fn [name]
                       (:results (edn/read-string (slurp (str name "-" group ".edn")))))
        project #(select-keys % [:benchmark :status :result-count :correctness :base-fact-count :input-digest])
        native (read-results "jolt")
        original (read-results "jvm")]
    (assert (= expected (count native) (count original)))
    (assert (= (mapv project native) (mapv project original)))
    (assert (every? #(and (= :ok (:status %)) (= :passed (get-in % [:correctness :status]))) native))
    (println "OPENRULEBENCH-VERIFIED" group expected)))
