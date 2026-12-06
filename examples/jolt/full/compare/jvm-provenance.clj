(ns datalevin.port.jvm-provenance
  "Compare the complete original ordered query vector with the pinned replay source."
  (:require [clojure.edn :as edn]
            [datalevin-bench.core :as job]))

(let [corpus (edn/read-string (slurp (System/getenv "JVM_CAPTURE_CORPUS")))
      actual (mapv (fn [id]
                     [id (var-get (ns-resolve 'datalevin-bench.core id))])
                   job/queries)]
  (when-not (= 113 (count actual) (count corpus))
    (throw (ex-info "Unexpected query vector size"
                    {:actual (count actual) :corpus (count corpus)})))
  (when-not (= corpus actual)
    (throw (ex-info "Pinned original query vector differs from replay corpus"
                    {:actual-count (count actual) :corpus-count (count corpus)})))
  (println "JVM-PROVENANCE-PASSED" (count actual) "ordered query forms equal"))
(shutdown-agents)
