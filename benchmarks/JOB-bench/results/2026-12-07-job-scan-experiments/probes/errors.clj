(require '[clojure.edn :as edn]
         '[datalevin.core :as d]
         '[datalevin.jolt.columns :as columns])
(let [root (System/getenv "GEN_DB")
      [_ form expected] (nth (edn/read-string (slurp (str root "/oracle.edn"))) 2)
      fault (fn [limit] (conj form [(list 'or (list '< '?reading limit) (list 'like '?weight "bad"))]))
      fails? (fn [db query]
               (try (d/q query db) false
                    (catch Exception e
                      (println "EXPECTED-NATIVE-PREDICATE-ERROR" (ex-message e))
                      true)))]
  (with-open [db (columns/open-db root)]
    (assert (= expected (vec (d/q form db))))
    (assert (fails? db (fault 100000)))
    (assert (= expected (vec (d/q form db))))
    (assert (fails? db (fault 673440)))
    (assert (= expected (vec (d/q form db)))))
  (println "JOB-ERROR-CLEANUP-VERIFIED"))
