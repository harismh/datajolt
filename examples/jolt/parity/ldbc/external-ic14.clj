(require '[clojure.string :as str] '[datalevin.core :as d]
         '[ldbc-snb-bench.core :as bench] '[ldbc-snb-bench.harness :as h]
         '[ldbc-snb-bench.queries.interactive :as ic] '[ldbc-snb-bench.queries.short :as shorts])
(let [[dir parameters output] *command-line-args*
      defs (vec (concat ic/all-queries shorts/all-queries))
      source (h/prepare-parameter-source parameters defs bench/sample-suite)
      schedule (h/build-schedule defs defs source (assoc h/default-options :parameter-count 10 :seed 42)
                                 bench/sample-result-counts)
      cases (filterv #(= "IC14" (get-in % [:query-def :name])) schedule)
      digest (:sha256 (h/schedule-artifact source schedule))]
  (assert (= "fe56d1363065654a593f31cbda5666ee7e2f6d4a136f82e062f1128fc36d5883" digest))
  (assert (= 10 (count cases)))
  (spit output "selection,source,left,right,left_present,right_present,result_count,result_sha256,query_ms\n")
  (with-open [conn (bench/get-conn dir)]
    (let [db (d/db conn)
          present? (fn [id] (some? (d/q '[:find ?e . :in $ ?id :where [?e :person/id ?id]] db id)))]
      (doseq [{:keys [query-def params selection-index source-index]} cases]
        (let [{:keys [person1-id person2-id]} params
              {:keys [rows execution-time]} (bench/run-query db query-def params)
              observation [selection-index source-index person1-id person2-id (present? person1-id)
                           (present? person2-id) (count rows) (h/result-digest rows) execution-time]]
          (assert (and (some? person1-id) (some? person2-id)))
          (spit output (str (str/join "," observation) "\n") :append true)
          (println "SF1-EXTERNAL-IC14" selection-index source-index (count rows)))))))
