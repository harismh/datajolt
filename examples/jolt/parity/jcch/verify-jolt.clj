(require '[clojure.edn :as edn]
         '[clojure.java.io :as io]
         '[datalevin-tpch.verify :as original]
         '[datalevin-tpch.queries :as query])

(let [[actuals reference out scope] *command-line-args*
      revision (:jvm-revision (edn/read-string (slurp (io/file reference "comparison.edn"))))
      files (sort-by #(.getName %) (filter #(.endsWith (.getName %) ".edn")
                                          (.listFiles (io/file actuals))))
      cases (mapv
              (fn [f]
                (let [{:keys [id mode status rows message]} (edn/read-string (slurp f))
                      stem (str (name mode) "-sqlite-q" id ".edn")
                      expected (edn/read-string (slurp (io/file reference stem)))
                      jvm-stem (str (name mode) "-" (subs revision 0 12) "-q" id ".edn")
                      jvm-rows (edn/read-string (slurp (io/file reference jvm-stem)))
                      match? (and (= status :returned) (original/results-match? id expected rows))
                      jvm-match? (and (= status :returned) (original/results-match? id jvm-rows rows))
                      limit (query/limit id)
                      boundary (when (and limit (<= limit (count expected))) (nth expected (dec limit)))
                      boundary-key? (partial #'original/same-ordering-key?
                                             (#'original/column-comparisons id) (query/ordering id))
                      tied (when boundary
                             (let [[prefix tail] (split-with #(not (boundary-key? boundary %)) expected)
                                   ties (count (take-while #(boundary-key? boundary %) tail))]
                               {:eligible ties :selected (- limit (count prefix))
                                :crosses-limit? (> (+ (count prefix) ties) limit)}))]
                  {:id id :mode mode :status status :matches? match?
                   :jvm-receipt-matches? jvm-match?
                   :sql-limit-boundary tied
                   :sqlite-unlimited (count expected) :jvm-rows (count jvm-rows) :actual-rows (count rows)
                   :error message}))
              files)]
  (spit out (pr-str cases))
  (println "JCCH-VERIFIED" (count (filter :matches? cases)) "/" (count cases))
  (println "JCCH-JVM-RECEIPTS" (count (filter :jvm-receipt-matches? cases)) "/" (count cases))
  (doseq [control (remove #(and (:matches? %) (:jvm-receipt-matches? %)) cases)] (prn control))
  (when scope
    (assert (= "--full" scope) "Unknown JCC-H comparison scope")
    (let [wanted (set (for [mode [:normal :skew], id (query/query-ids)] [mode id]))
          actual (map (juxt :mode :id) cases)]
      (assert (and (= (count wanted) (count actual)) (= wanted (set actual)))
              "The full comparison requires each query once for both parameter streams")))
  (assert (and (seq cases) (every? :matches? cases) (every? :jvm-receipt-matches? cases))))
(shutdown-agents)
