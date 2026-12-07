(require '[clojure.edn :as edn] '[clojure.string :as str])
(let [[native-file original-file answers-file output] *command-line-args*
      answers (edn/read-string (slurp answers-file))
      load-rows (fn [file] (mapv edn/read-string (str/split-lines (slurp file))))
      native (load-rows native-file)
      original (load-rows original-file)
      norm (fn [row]
             (mapv (fn [v] (cond (number? v) (.stripTrailingZeros (bigdec v))
                                 (string? v) (str/trimr v)
                                 :else v))
                   row))
      jolt-sha (:revision (first native))
      jvm-sha (:revision (first original))]
  (assert (= 480 (count native) (count original) (count answers)))
  (assert (= (mapv :label native) (mapv :label original)))
  (assert (= (set (keys answers)) (set (map :label native))))
  (assert (every? #(and (= :jolt (:engine %)) (= jolt-sha (:revision %))) native))
  (assert (every? #(and (= :jvm (:engine %)) (= jvm-sha (:revision %))) original))
  (assert (= "fc56446e29e0384e4ce5e373c29b6c524c263255" jvm-sha))
  (let [rows (mapv (fn [j v]
                     (let [label (:label v)
                           sql (get answers label)]
                       (assert (= (norm sql) (norm (:actual j)) (norm (:actual v))) label)
                       {:label label :jolt-row (:actual j) :jvm-row (:actual v) :published-sql sql
                        :jolt-ms (:milliseconds j) :jvm-ms (:milliseconds v)}))
                   native original)
        nonempty (count (filter #(some some? (:jolt-row %)) rows))]
    (spit output (pr-str {:jolt jolt-sha :jvm jvm-sha :queries 480
                          :with-non-null-minimum nonempty :rows rows}))
    (println "DSB-ORIGINAL-THREE-WAY" (count rows) nonempty)))
