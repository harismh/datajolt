(require '[clojure.edn :as edn]
         '[datalevin.core :as d]
         '[datalevin.jolt.columns :as columns])
(let [root (System/getenv "GEN_DB")
      cases (edn/read-string (slurp (str root "/oracle.edn")))]
  (assert (= 8 (count cases)))
  (doseq [phase ["opened" "reopened"]]
    (with-open [db (columns/open-db root)]
      (doseq [pass ["first" "retained"]]
        (doseq [[label query expected] cases]
          (let [t (System/nanoTime)
                actual (vec (d/q query db))
                ns (- (System/nanoTime) t)]
            (assert (= expected actual) (pr-str [phase pass label expected actual]))
            (prn ["HELD-OUT" phase pass label ns actual])))
        (doseq [[query expected] (edn/read-string (slurp (str root "/multiplicity.edn")))]
          (assert (= expected (vec (d/q query db)))))
        (println "HELD-OUT-VERIFIED" phase pass (count cases))))))
