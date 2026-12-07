(require '[clojure.edn :as edn] '[clojure.java.io :as io] '[idoc-bench.core :as idoc])
(let [[native-dir jvm-dir native-rev jvm-rev output & selected] *command-line-args*
      _ (assert (and (= 40 (count native-rev)) (= 40 (count jvm-rev))))
      cases (or (seq selected) (for [d ["strict" "relaxed"] t [1 4] w ["A" "C" "F"]] (str d "-" t "-" w)))
      read-case (fn [root name role] (edn/read-string (slurp (io/file root name (str role ".edn")))))
      evidence (fn [m] [(:configuration m) (:schedule m)
                        (mapv #(select-keys % [:sample-count :system :correctness]) (:results m))])
      results (mapv
                (fn [name]
                  (let [[a b c d] (for [root [native-dir jvm-dir] role ["warmup" "measurement"]]
                                    (read-case root name role))
                        _ (assert (idoc/validate-pass-pair a b) name)
                        _ (assert (idoc/validate-pass-pair c d) name)
                        signatures (map evidence [a b c d])
                        _ (assert (apply = signatures) name)
                        _ (assert (every? #(= :passed (get-in % [:results 0 :correctness :status])) [a b c d]))
                        j b v d]
                    {:cell name :jolt native-rev :jvm jvm-rev :sample-count (get-in j [:results 0 :sample-count])
                     :schedule (:schedule j) :full-configuration (:configuration j)
                     :correctness (get-in j [:results 0 :correctness])
                     :jolt-measurement (select-keys (first (:results j)) [:elapsed-ms :throughput-ops-per-second])
                     :jvm-measurement (select-keys (first (:results v)) [:elapsed-ms :throughput-ops-per-second])
                     :jolt-traces (vec (sort (keys (get-in j [:results 0 :idoc-trace]))))
                     :jvm-traces (vec (sort (keys (get-in v [:results 0 :idoc-trace]))))}))
                cases)]
  (spit output (pr-str {:pairs (count results) :results results}))
  (println "IDOC-REMOTE-EXACT" (count results)))
