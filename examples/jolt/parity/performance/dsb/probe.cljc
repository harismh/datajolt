(ns dsb-physical-probe
  (:refer-clojure :exclude [run!])
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]
            [datalevin-tpcds.query :as queries]
            #?@(:jolt [] :clj [[datalevin.query :as dq] [datalevin.query.cache :as cache]])))

(defn run! [database manifest output mode passes labels]
  (let [all (:cases (edn/read-string (slurp manifest)))
        selected (into {} (map (juxt :label identity) all))
        db (d/empty-db database)
        run (fn []
              (doseq [i (range passes) label labels]
                (let [{:keys [datalog nullable projection-bases expected]} (selected label)
                      _ (assert datalog label)
                      _ (println "DSB-PROBE-START" i label)
                      _ (flush)
                      start (System/nanoTime)
                      actual (queries/minimum-row nullable projection-bases (d/q datalog db))
                      ms (/ (- (System/nanoTime) start) 1e6)
                      normalize (fn [row] (mapv #(if (number? %) (double %) %) row))
                      _ (assert (= (normalize actual) (normalize expected)) label)
                      row {:pass i :label label :milliseconds ms :actual actual}
                      row #?(:jolt row :clj (if (= mode :explain)
                                              (assoc row :explain (d/explain {:run? true} datalog db))
                                              row))]
                  (spit output (str (pr-str row) "\n") :append true)
                  (println "DSB-PROBE-END" i label ms)
                  (flush))))]
    (try #?(:jolt (run) :clj (binding [dq/*cache?* false cache/*cache?* false] (run)))
         (finally (d/close-db db)))))
