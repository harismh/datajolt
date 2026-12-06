(require '[clojure.edn :as edn] '[idoc-bench.core :as idoc])
(let [[warm-jvm measured-jvm warm-jolt measured-jolt out] *command-line-args*
      [a b c d] (map #(edn/read-string (slurp %)) [warm-jvm measured-jvm warm-jolt measured-jolt])
      comparable (fn [m] [(:schedule m) (:configuration m)
                           (mapv #(select-keys % [:sample-count :system :correctness]) (:results m))])]
  (assert (idoc/validate-pass-pair a b))
  (assert (idoc/validate-pass-pair c d))
  (assert (= (comparable b) (comparable d)))
  (spit out (pr-str {:matched true :jvm-pair true :jolt-pair true :evidence (comparable d)}))
  (println "IDOC-ORIGINAL-PAIRS-OK"))
