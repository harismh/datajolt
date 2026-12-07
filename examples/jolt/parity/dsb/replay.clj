(ns jolt.dsb-replay
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [datalevin.core :as d]
            [datalevin.jolt.columns :as columns]))

(defn comparable-row [row]
  (mapv (fn [value]
          (cond
            (number? value) (.stripTrailingZeros ^java.math.BigDecimal (bigdec value))
            (string? value) (str/trimr value)
            :else value))
        row))

(defn minimum-row [nullable bases rows]
  (mapv (fn [sentinel base value]
          (when (and (some? value) (not= sentinel value))
            (if (and base (not= value Long/MAX_VALUE))
              (- (long value) (long base))
              value)))
        nullable bases (or (first rows) (repeat (count nullable) nil))))

(defn observe [database {:keys [label datalog nullable projection-bases expected]}]
  (try
    (let [result (d/q datalog database)
          actual (minimum-row nullable projection-bases result)
          match? (= (comparable-row expected) (comparable-row actual))]
      {:label label :status (if match? :match :mismatch) :expected expected :actual actual})
    (catch Exception failure
      {:label label :status :error :message (ex-message failure)})))

(defn replay [manifest store evidence & labels]
  (let [{:keys [source cases]} (edn/read-string (slurp manifest))
        selected (if (seq labels) (filterv (comp (set labels) :label) cases) cases)]
    (assert (= (count selected) (if (seq labels) (count labels) 480)))
    (with-open [db (columns/open-db store)
                out (io/writer evidence)]
      (let [counts (reduce (fn [counts control]
                             (let [{:keys [label status] :as result} (observe db control)]
                               (.write out (str (pr-str result) "\n"))
                               (.flush out)
                               (when (or (seq labels) (not= :match status))
                                 (println "DSB" label status (or (:message result) (:actual result))))
                               (update counts status (fnil inc 0))))
                           {} selected)]
        (println "DSB-REPLAY" source counts)
        (assert (= {:match (count selected)} counts))))))

(when (seq *command-line-args*)
  (apply replay *command-line-args*))
