(ns ldbc-full-parity
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [ldbc-snb-bench.core :as bench]))

(defn verify! [dir output role query-ids]
  (let [oracle (into {} (map edn/read-string) (str/split-lines (slurp "sf1-exact-fc56446e.ednl")))
        original bench/run-query
        seen (atom #{})
        report (with-redefs [bench/run-query
                             (fn [db q params]
                               (let [result (original db q params)
                                     id (:name q)
                                     rows (:rows result)
                                     matched (= rows (get oracle id))]
                                 (spit (str output "/typed.ednl")
                                       (str (pr-str {:id id :rows (count rows) :matched matched
                                                     :query-ms (:execution-time result)}) "\n") :append true)
                                 (assert matched (str "Different typed SF1 rows in " id))
                                 (swap! seen conj id)
                                 result))]
                 (bench/run-benchmark {:db-path dir :query-names query-ids :run-role role
                                       :results-path (str output "/rows.csv")
                                       :perf-path (str output "/perf.csv")
                                       :output (str output "/report.edn")}))]
    (assert (zero? (:exit-code report)))
    (assert (= (if (seq query-ids) (set query-ids) (set (keys oracle))) @seen))
    (println "LDBC-FULL-CLI-VERIFIED" role (count @seen))))
