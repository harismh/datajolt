(require '[clojure.edn :as edn] '[datalevin.core :as d]
         '[datalevin-tpcds.query :as queries] '[datalevin-tpcds.runner :as runner])
(let [[data-dir db-dir answers-file output engine revision] *command-line-args*
      expected (edn/read-string (slurp answers-file))
      originals queries/workload-queries
      original-q d/q
      original-min queries/minimum-row
      labels (volatile! nil)
      calls (volatile! 0)
      elapsed (volatile! nil)]
  (assert (and (#{"jvm" "jolt"} engine) (= 40 (count revision))))
  (assert (= 480 (count expected)))
  (with-open [out (clojure.java.io/writer output)]
    (with-redefs [queries/workload-queries (fn [w] (let [qs (originals w)]
                                                 (vreset! labels (mapv :label qs))
                                                 qs))
                  d/q (fn [form db]
                        (let [start (System/nanoTime) rows (original-q form db)]
                          (vreset! elapsed (/ (- (System/nanoTime) start) 1000000.0))
                          rows))
                  queries/minimum-row
                  (fn [nullable bases rows]
                    (let [actual (original-min nullable bases rows)
                          label (nth @labels @calls)]
                      (.write out (str (pr-str {:label label :actual actual :expected (expected label)
                                               :milliseconds @elapsed :engine (keyword engine) :revision revision}) "\n"))
                      (.flush out)
                      (vswap! calls inc)
                      actual))]
      (runner/verify-answers {:data-dir data-dir :db-dir db-dir :answers-file answers-file})))
  (assert (= 480 @calls))
  (println "DSB-ORIGINAL-CLI-VERIFIED" @calls))
