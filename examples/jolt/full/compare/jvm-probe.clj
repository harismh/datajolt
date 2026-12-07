(ns datalevin.port.jvm-probe
  "Check representative original results on a separately opened real JVM reader."
  (:require [clojure.java.io :as io]
            [datalevin-bench.core :as job]
            [datalevin.core :as d]))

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

(let [database (System/getenv "JVM_CAPTURE_DB")
      test-source (System/getenv "JVM_CAPTURE_TEST")
      expected (expected-results test-source)
      conn (d/get-conn database)]
  (try
    (let [db (d/db conn)
          actual (into {}
                       (map (fn [id]
                              (let [form (var-get (ns-resolve 'datalevin-bench.core id))]
                                [id (vec (d/q form db))])))
                       ['q-1a 'q-2c])]
      (doseq [id ['q-1a 'q-2c]]
        (when-not (= (get expected id) (get actual id))
          (throw (ex-info "Live JVM probe disagrees with original assertion"
                          {:query id :expected (get expected id) :actual (get actual id)}))))
      (when-not (and (seq (get actual 'q-1a)) (empty? (get actual 'q-2c)))
        (throw (ex-info "Representative live probe did not cover nonempty and empty results"
                        {:actual actual})))
      (println "JVM-PROBE-PASSED"
               (pr-str {:q-1a (count (get actual 'q-1a))
                        :q-2c (count (get actual 'q-2c))})))
    (finally (d/close conn))))
(shutdown-agents)
