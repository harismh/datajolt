(ns ldbc-external-sf1
  (:require [ldbc-snb-bench.core :as bench]
            [ldbc-snb-bench.harness :as h]
            [ldbc-snb-bench.queries.interactive :as ic]
            [ldbc-snb-bench.queries.short :as is]
            [datalevin.core :as d]))

(defn verify! [dir parameters expected output ids]
  (let [defs (vec (concat ic/all-queries is/all-queries))
        source (h/prepare-parameter-source parameters defs bench/sample-suite)
        schedule (h/build-schedule defs defs source (assoc h/default-options :parameter-count 10 :seed 42)
                                   bench/sample-result-counts)
        digest (:sha256 (h/schedule-artifact source schedule))
        conn (bench/get-conn dir)]
    (try
      (assert (= "fe56d1363065654a593f31cbda5666ee7e2f6d4a136f82e062f1128fc36d5883" digest))
      (let [db (d/db conn)]
        (doseq [{:keys [query-def params selection-index source-index]} schedule
                :let [id (:name query-def) key [id selection-index source-index]]
                :when (and (contains? ids id) (contains? expected key))]
          (let [{:keys [rows execution-time]} (bench/run-query db query-def params)
                actual [(count rows) (h/result-digest rows)]
                matches (= actual (get expected key))]
            (spit output (str (pr-str {:key key :actual actual :matches matches
                                       :milliseconds execution-time :rows rows}) "\n") :append true)
            (assert matches (str "External SF1 result differs at " key))
            (println "SF1-EXTERNAL-MATCH" key (count rows)))))
      (finally (d/close conn)))))
