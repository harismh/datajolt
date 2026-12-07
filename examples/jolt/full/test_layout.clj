(ns full.test-layout
  (:require [datalevin.core :as d]
            [datalevin.jolt.columns :as bulk]))

(defn check! [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Mixed-width layout mismatch" {:expected expected :actual actual}))))

(defn rejects? [f]
  (try (f) false (catch Exception _ true)))

(let [narrow (System/getenv "JOLT_LAYOUT_NARROW")
      wide (System/getenv "JOLT_LAYOUT_WIDE")
      corrupt (System/getenv "JOLT_LAYOUT_CORRUPT")
      check-store (fn [path]
                    (with-open [db (bulk/open-db path)]
                      (check! [[1 "first"]]
                              (d/q '[:find (min ?e) (min ?v) :where [?e :fact/text ?v]] db))
                      (check! [[1 2]]
                              (d/q '[:find (min ?e) (min ?v) :where [?e :fact/narrow ?v]] db))
                      (check! [[2 4294967301]]
                              (d/q '[:find (min ?e) (min ?v) :where [?e :fact/wide ?v]] db))
                      (check! [[-9223372036854775808]]
                              (d/q '[:find (min ?v) :where [?e :fact/score ?v]] db))
                      (check! []
                              (d/q '[:find (min ?e) :where [?e :fact/score ?v] [(= ?e 4)]] db))))]
  (check-store narrow)
  (check-store wide)
  (check! true (rejects? #(bulk/open-db corrupt)))
  (println "LAYOUT-REPL-PASSED" {:stores 2 :wide-reference true :signed-long true
                                  :sparse-presence true :invalid-width-rejected true}))
