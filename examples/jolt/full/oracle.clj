(require '[datalevin.core :as d] '[clojure.java.io :as io])
(load-file "../../benchmarks/JOB-bench/src/datalevin_bench/core.clj")

(defn published-rows []
  (let [path "../../benchmarks/JOB-bench/test/datalevin_bench/core_test.clj"]
    (with-open [reader (java.io.PushbackReader. (io/reader path))]
      (let [forms (take-while #(not= ::eof %) (repeatedly #(read {:eof ::eof} reader)))
            test (first (filter #(and (seq? %) (= 'deftest (first %))
                                      (= 'correct-results-test (second %))) forms))
            cases (first (filter #(and (seq? %) (= 'are (first %))) (tree-seq seq? seq test)))]
        (into {} (for [[var rows] (partition 2 (drop 3 cases))]
                   [(symbol (name var)) rows]))))))

(let [[dbdir corpus oracle] *command-line-args*
      value #(var-get (ns-resolve 'datalevin-bench.core %))
      queries (mapv (fn [id] [id (value id)]) (value 'queries))
      published (published-rows)]
  (when-not (and (= 113 (count queries)) (= (set (map first queries)) (set (keys published))))
    (throw (ex-info "Unexpected JOB registry or published cases" {})))
  (with-open [conn (d/get-conn dbdir)]
    (let [db (d/db conn)
          results (into {} (for [[id query] queries] [id (d/q query db)]))]
      (when-not (= published results)
        (throw (ex-info "JVM database differs from original JOB assertions"
                        {:queries (vec (filter #(not= (get published %) (get results %)) (keys published)))})))
      (spit corpus (pr-str queries))
      (spit oracle (pr-str results))))
  (println "JVM-ORACLE" (count queries)))
