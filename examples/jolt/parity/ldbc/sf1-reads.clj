(ns ldbc-sf1-public
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [datalevin.core :as d]
            [ldbc-snb-bench.queries.common]))

(defn verify! [dir ids capture]
  (let [{:keys [cases]} (edn/read-string (slurp "typed-jvm.edn"))
        oracle (edn/read-string (slurp "sf1-recorded-jvm-rows.edn"))]
    (with-open [conn (d/get-conn dir)]
      (d/with-db conn
        (fn [db]
          (doseq [id ids]
            (let [{:keys [query inputs]} (or (first (filter #(= id (:id %)) cases))
                                             (throw (ex-info "Unknown LDBC case" {:id id})))
                  expected (get oracle (str/upper-case (name id)))
                  before (System/nanoTime)
                  actual (vec (apply d/q query db inputs))
                  elapsed (/ (- (System/nanoTime) before) 1e6)
                  report {:id id :revision (:revision db) :count (count actual)
                          :expected-count (count expected) :matched (= expected actual)
                          :milliseconds elapsed :rows actual}]
              (spit capture (str (pr-str report) "\n") :append true)
              (assert (:matched report) (str id " " (count actual) " returned, " (count expected) " expected"))
              (println "LDBC-SF1-ROWS-OK" id (count actual) elapsed))))))))
