(ns fixture-comparison
  (:require [clojure.edn :as edn] [datalevin.core :as d] [datalevin.jolt.columns :as columns]))
(load-file "../../test/jolt/job.clj")

(defn compare! [references store transaction-dir output]
  (let [{:keys [schema items jvm]} (edn/read-string (slurp references))
        run (fn [db] (into {} (map (fn [[id query]] [id (d/q query db)]) items)))]
    (with-open [conn (d/get-conn transaction-dir schema)]
      (d/transact! conn job-probe/fixture))
    (let [ordinary (with-open [conn (d/get-conn transaction-dir)] (run (d/db conn)))
          scoped (with-open [conn (d/get-conn transaction-dir)] (d/with-db conn run))
          immutable (with-open [db (columns/open-db store)] (run db))]
      (doseq [[id _] items]
        (let [rows {:query id :jvm (get jvm id) :ordinary (get ordinary id)
                    :scoped (get scoped id) :immutable (get immutable id)}]
          (when-not (and (every? #(contains? % id) [jvm ordinary scoped immutable])
                         (= (:jvm rows) (:ordinary rows) (:scoped rows) (:immutable rows)))
            (throw (ex-info "Different fixture rows" rows)))
          (spit output (str (pr-str rows) "\n") :append true)))
      (println "FIXTURE-COMPARED" (count items) "NONEMPTY" (count (filter seq (vals scoped)))))))
