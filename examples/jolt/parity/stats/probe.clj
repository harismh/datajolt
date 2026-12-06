(ns stats-parity
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [datalevin.core :as d]))

(defn check! [fixture-path fresh-db-path oracle-path count-plan]
  (when (.exists (io/file fresh-db-path))
    (throw (ex-info "Choose a fresh database path for this fixture" {:path fresh-db-path})))
  (let [{:keys [schema tx queries]} (edn/read-string (slurp fixture-path))
        oracle (edn/read-string (slurp oracle-path))]
    (when-not (= (range 1 147) (map first queries) (map first oracle))
      (throw (ex-info "Expected all 146 original bindings in order" {})))
    (let [conn (d/create-conn fresh-db-path schema)]
      (try
        (d/transact! conn tx)
        (let [db (d/db conn)
              counts (mapv (fn [[id query] [_ expected]]
                             (let [rows (vec (sort (d/q query db)))]
                               (when-not (= expected rows)
                                 (throw (ex-info "Different public query rows" {:binding id})))
                               (when (and count-plan (not= (count rows) (count-plan query db)))
                                 (throw (ex-info "Different count-plan cardinality" {:binding id})))
                               (count rows)))
                           queries oracle)]
          {:bindings (count counts) :nonempty (count (filter pos? counts))
           :rows (reduce + counts)})
        (finally (d/close conn))))))
