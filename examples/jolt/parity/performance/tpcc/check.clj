(require '[clojure.edn :as edn])
(let [[native-path jvm-path] *command-line-args*
      [native jvm] (mapv #(edn/read-string (slurp %)) [native-path jvm-path])
      timing (fn [xs]
               (let [values (sort xs) n (count values)]
                 (/ (+ (nth values (quot (dec n) 2)) (nth values (quot n 2))) 2.0)))]
  (assert (= (mapv #(select-keys % [:threshold :trace? :result]) native)
             (mapv #(select-keys % [:threshold :trace? :result]) jvm)))
  (assert (= 18 (count native)))
  (doseq [[engine rows] [[:jolt native] [:jvm jvm]]]
    (let [traced (take-last 6 rows) hot (remove :trace? rows)]
      (doseq [row traced]
        (assert (= [:db :entid :query :index-range :query] (mapv first (:events row))))
        (assert (= 20 (nth (nth (:events row) 3) 2))))
      (let [stage-durations (mapv #(second (last (:events %))) traced)]
        (prn {:engine engine :untraced-warm-median-ms (timing (map :ms hot))
              :last-traced-six-ms (reduce + (map :ms traced))
              :final-q-traced-six-ms (reduce + stage-durations)
              :final-q-median-ms (timing stage-durations)
              :answers (mapv (comp :low-stock :result) (take 3 rows))}))))
  (prn :exact-paired-calls 18))
