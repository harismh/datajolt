(require '[clojure.test :as test]
         'ldbc-snb-bench.parameters-test
         'ldbc-snb-bench.harness-test
         'ldbc-snb-bench.comparison-test)

(let [namespaces '[ldbc-snb-bench.parameters-test
                   ldbc-snb-bench.harness-test
                   ldbc-snb-bench.comparison-test]
      result (apply test/run-tests namespaces)]
  (assert (test/successful? result))
  (spit (str (first *command-line-args*) "/jvm-auxiliary.edn")
        (pr-str {:namespaces namespaces :jvm result}))
  (shutdown-agents))
