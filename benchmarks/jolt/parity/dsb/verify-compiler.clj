(ns jolt.dsb-compiler-verify
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [datalevin.core :as d]
            [datalevin-tpcds.data :as data]
            [datalevin-tpcds.query :as query]))

(defn comparable-row [row]
  (mapv (fn [value]
          (cond
            (number? value) (.stripTrailingZeros ^java.math.BigDecimal (bigdec value))
            (string? value) (str/trimr value)
            :else value))
        row))

(defn verify [data-dir forms-file db-dir output-file]
  (let [{:keys [source cases]} (edn/read-string (slurp forms-file))
        workload (data/read-workload data-dir)
        queries (query/workload-queries workload)
        _ (assert (= (count cases) (count queries) 480))
        expected-by-label (into {} (map (juxt :label identity) cases))]
    (with-open [conn (d/get-conn db-dir)
                out (io/writer output-file)]
      (let [db (d/db conn)
            counts (reduce (fn [counts {:keys [label datalog nullable projection-bases] :as compiled}]
                             (let [expected (:expected (expected-by-label label))
                                   start (System/nanoTime)
                                   raw (d/q datalog db)
                                   actual (query/minimum-row nullable projection-bases raw)
                                   elapsed (- (System/nanoTime) start)
                                   matched (= (comparable-row expected) (comparable-row actual))
                                   record {:label label :status (if matched :match :mismatch)
                                           :elapsed-ns elapsed :raw raw :actual actual :expected expected}]
                               (.write out (str (pr-str record) "\n"))
                               (.flush out)
                               (when-not matched (prn record))
                               (update counts (:status record) (fnil inc 0))))
                           {} queries)]
        (prn {:source source :count (count queries) :results counts})
        (assert (= {:match 480} counts))
        counts))))

(when (seq *command-line-args*)
  (apply verify *command-line-args*))
