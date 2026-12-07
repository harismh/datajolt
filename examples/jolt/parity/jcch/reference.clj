(ns datalevin-jolt.jcch-reference
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [datalevin.core :as d]
            [datalevin-tpch.common :as c]
            [datalevin-tpch.datalevin :as dt]
            [datalevin-tpch.queries :as q]
            [datalevin-tpch.verify :as verify]))

(defn- write-edn! [file value]
  (with-open [w (io/writer file)]
    (binding [*out* w *print-length* nil *print-level* nil]
      (prn value))))

(defn- upstream-revision []
  (let [source (io/file (.toURI (io/resource "datalevin_tpch/verify.clj")))
        {:keys [exit out err]} (shell/sh "git" "-C" (.getParent source) "rev-parse" "HEAD")]
    (when-not (zero? exit) (throw (ex-info "Could not identify the JVM revision" {:error err})))
    (str/trim out)))

(defn- capture-mode! [db sqlite out revision mode inputs]
  (let [config (c/workload {:workload :jcch :data-dir inputs})
        forms (q/workload-queries config)]
    (mapv (fn [n]
            (let [expected (#'verify/sqlite-rows sqlite (#'verify/reference-sql config n))
                  actual (#'verify/datalevin-rows db (forms n) 120000)
                  match? (verify/results-match? n expected actual)
                  prefix (str (name mode) "-")]
              (write-edn! (io/file out (str prefix "sqlite-q" n ".edn")) expected)
              (write-edn! (io/file out (str prefix (subs revision 0 12) "-q" n ".edn")) actual)
              {:mode mode :query n :sqlite-unlimited (count expected)
               :jvm-rows (count actual) :match? match?}))
          (q/query-ids))))

(defn capture!
  "Save comparable JVM and SQLite answers for the two JCC-H parameter streams."
  [db-dir sqlite-file normal-dir skew-dir output-dir]
  (let [revision (upstream-revision)
        out (io/file output-dir)]
    (doseq [f [(io/file db-dir "data.mdb") (io/file sqlite-file)
               (io/file normal-dir "parameters.tsv") (io/file skew-dir "parameters.tsv")]]
      (when-not (.isFile f) (throw (ex-info "Missing reference input" {:path (str f)}))))
    (.mkdirs out)
    (let [conn (d/get-conn db-dir)]
      (try
        (dt/require-reference-schema! conn)
        (let [db (d/db conn)
              counts (#'verify/table-counts! db sqlite-file)
              model (#'verify/model-checks! db counts)
              cases (into (capture-mode! db sqlite-file out revision :normal normal-dir)
                          (capture-mode! db sqlite-file out revision :skew skew-dir))
              report {:jvm-revision revision :table-counts counts :model model :cases cases}]
          (write-edn! (io/file out "comparison.edn") report)
          (when-not (every? :match? cases)
            (throw (ex-info "JCC-H reference mismatch" {:queries (filterv (complement :match?) cases)})))
          report)
        (finally (d/close conn))))))

(when (seq *command-line-args*)
  (when-not (= 5 (count *command-line-args*))
    (throw (ex-info "Expected JVM db, SQLite file, normal inputs, skew inputs and output directory" {})))
  (let [report (apply capture! *command-line-args*)]
    (println (:jvm-revision report) (count (:cases report)) "JCC-H cases matched SQLite"))
  (shutdown-agents))
