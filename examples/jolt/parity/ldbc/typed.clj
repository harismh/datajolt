(ns ldbc-typed-fixture
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]
            [ldbc-snb-bench.queries.common]))

(defn run! [gate-file store out]
  (let [{:keys [typed-schema typed-facts cases]} (edn/read-string (slurp gate-file))]
    (with-open [writer (d/create-conn store typed-schema)]
      (d/fill-db @writer (map (fn [[_ e a v]] (d/datom e a v)) typed-facts)))
    (with-open [reader (d/get-conn store)]
      (let [results (mapv
                      (fn [{:keys [id query inputs jvm]}]
                        (let [actual (try {:status :returned :rows (vec (apply d/q query @reader inputs))}
                                          (catch Exception e {:status :error :message (ex-message e)}))
                              compared? (= :returned (:status jvm))]
                          (when compared?
                            (assert (= (vec (:rows jvm)) (:rows actual)) (str id " " actual)))
                          {:id id :actual actual :typed-jvm jvm :compared compared?}))
                      cases)
            comparable (filter :compared results)
            facts (d/count-datoms @reader nil nil nil)]
        (assert (= 684 facts))
        (assert (= 21 (count results)))
        (assert (= 20 (count comparable)))
        (assert (= [:ic10] (mapv :id (remove :compared results))))
        (spit out (pr-str {:facts facts :comparable (count comparable)
                           :nonempty (count (filter #(seq (get-in % [:actual :rows])) comparable))
                           :results results}))
        (println "LDBC-TYPED-FIXTURE-OK" facts (count comparable))))))
