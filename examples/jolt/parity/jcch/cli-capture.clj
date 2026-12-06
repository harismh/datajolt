(ns jolt.jcch-cli-capture
  (:require [clojure.java.io :as io]
            [datalevin.core :as d]
            [datalevin-bench.host :as host]
            [datalevin-tpch.datalevin :as bench]))

(defn capture! [mode parameters database output]
  (assert (#{"normal" "skew"} mode) "Expected a JCC-H parameter stream")
  (let [directory (io/file output)
        csv-file (io/file directory (str mode ".csv"))
        query d/q
        write-csv d/write-csv
        pending (volatile! nil)]
    (.mkdirs directory)
    (when (.exists csv-file)
      (throw (ex-info "A CSV for this stream already exists" {:file (str csv-file)})))
    (with-redefs [host/macos? (constantly false)
                  d/q (fn [& args]
                        (let [result (apply query args)]
                          (vreset! pending [result])
                          result))
                  d/write-csv
                  (fn [writer records & options]
                    ;; The original runner has finished timing this query before
                    ;; it writes the CSV line. Keep at most one result alive.
                    (let [[id row-count] (first records)]
                      (when (number? id)
                        (assert (some? @pending) "Missing result for CSV row")
                        (let [value (first @pending)
                              rows (if (coll? value) (mapv vec value) [[value]])]
                          (assert (= row-count (count rows)))
                          (spit (io/file directory (str mode "-q" id ".edn"))
                                (pr-str {:id id :mode (keyword mode) :status :returned :rows rows})))
                        (vreset! pending nil)))
                    (apply write-csv writer records options))]
      (bench/bench {:workload :jcch :data-dir parameters :dir database
                   :queries :all :out (str csv-file)}))))

(when (seq *command-line-args*) (apply capture! *command-line-args*))
