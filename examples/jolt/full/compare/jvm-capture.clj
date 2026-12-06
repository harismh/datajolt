(ns datalevin.port.jvm-capture
  "Run upstream's 113 original public d/q forms and retain their actual EDN rows."
  (:require [clojure.java.io :as io]
            [clojure.edn :as edn]
            [datalevin-bench.core :as job]
            [datalevin.core :as d]
            [datalevin.query :as query]
            [datalevin.util :as util])
  (:import [datalevin.utl LRUCache]))

(defn- expected-results [test-source]
  (with-open [reader (java.io.PushbackReader. (io/reader test-source))]
    (let [forms (take-while #(not= ::eof %)
                            (repeatedly #(read {:eof ::eof} reader)))
          test (first (filter #(and (seq? %) (= 'deftest (first %))
                                    (= 'correct-results-test (second %))) forms))
          cases (first (filter #(and (seq? %) (= 'are (first %)))
                               (tree-seq seq? seq test)))]
      (into {} (map (fn [[variable rows]] [(symbol (name variable)) rows]))
            (partition 2 (drop 3 cases))))))

(defn- write-pass! [writer database expected phase seed]
  (binding [query/*cache?* false
            util/*reservoir-sampling-seed* seed]
    (doseq [variable job/queries]
      ;; Match the established control: results uncached and plan cache cleared
      ;; before each seeded query, including the warm pass.
      (when seed (.clear ^LRUCache query/*plan-cache*))
      (let [form (var-get (ns-resolve 'datalevin-bench.core variable))
            start (System/nanoTime)
            rows (vec (d/q form database))
            elapsed-ns (- (System/nanoTime) start)
            oracle (get expected variable)]
        (when-not (= rows oracle)
          (throw (ex-info "Upstream assertion mismatch"
                          {:phase phase :seed seed :query variable
                           :expected oracle :actual rows})))
        (.write writer
                (str (pr-str {:phase phase :seed seed
                              :query (subs (name variable) 2)
                              :elapsed-ns elapsed-ns :rows rows})
                     "\n"))
        (.flush writer)))))

(let [database (System/getenv "JVM_CAPTURE_DB")
      test-source (System/getenv "JVM_CAPTURE_TEST")
      output (System/getenv "JVM_CAPTURE_OUTPUT")
      expected (expected-results test-source)]
  (when-not (and database test-source output)
    (throw (ex-info "Set JVM_CAPTURE_DB, JVM_CAPTURE_TEST and JVM_CAPTURE_OUTPUT" {})))
  (assert (= 113 (count job/queries) (count expected)))
  (assert (= (set job/queries) (set (keys expected))))
  (with-open [writer (io/writer output)]
    (.write writer
            (str (pr-str {:phase :metadata
                          :source-revision "fc56446e29e0384e4ce5e373c29b6c524c263255"
                          :query-count (count job/queries)
                          :database database
                          :cache-policy {:result-cache false
                                         :plan-cache :clear-before-each-seeded-query}
                          :passes [{:phase :warm :seed 397}
                                   {:phase :retained-1 :seed 397}
                                   {:phase :retained-2 :seed 396}]})
                 "\n"))
    (let [conn (d/get-conn database)]
      (try
        (let [db (d/db conn)]
          (write-pass! writer db expected :warm 397)
          (write-pass! writer db expected :retained-1 397)
          (write-pass! writer db expected :retained-2 396))
        (finally (d/close conn)))))
  (println "JVM-CAPTURE-PASSED" 339))
(shutdown-agents)
