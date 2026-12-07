(ns math-original-parity
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]
            [datalevin-bench.core :as math]))

(defn verify! [expected-dir output]
  (let [facts (count math/datoms)
        pairs [[math/run-q1 math/q1-conn] [math/run-q2 math/q2-conn]
               [math/run-q3 math/q3-conn] [math/run-q4 math/q4-conn]]]
    (println "MATH-ORIGINAL-DATOMS" facts)
    (doseq [[i [query conn]] (map-indexed vector pairs)]
      (let [id (inc i)
            expected (set (edn/read-string (slurp (str expected-dir "/fc56446e-q" id "-rules.edn"))))
            actual (set (query (d/db conn)))]
        (assert (= expected actual) (str "Different full relation for Math Q" id))
        (spit output (str (pr-str {:query id :facts facts :answers (count actual) :matched true}) "\n") :append true)
        (println "MATH-ORIGINAL-ROWS" id (count actual))
        (d/close conn)))))
