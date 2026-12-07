(ns datascript-timing
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [datalevin-bench.core :as core]))

(def read-modes
  ["q1" "q2" "q2-switch" "q3" "q4" "q5" "qpred1" "qpred2"])
(def rule-modes
  ["rules-wide-3x3" "rules-wide-5x3" "rules-wide-7x3" "rules-wide-4x6"
   "rules-long-10x3" "rules-long-30x3" "rules-long-30x5"])
(def write-modes ["add-1" "add-5" "add-all" "init" "retract-5"])
(def modes (into [] cat [read-modes rule-modes write-modes]))

(defn run-suite! [input output revision]
  (let [people (edn/read-string (slurp input))]
    (assert (= 20000 (count people) (count (set (map :db/id people)))))
    (assert (= 20 (count modes) (count (distinct modes))))
    (assert (= [500 1000 10 5] [core/*warmup-t* core/*bench-t* core/*step* core/*repeats*]))
    (with-redefs [core/people20k people]
      (require 'datalevin-bench.datalevin)
      (let [main (ns-resolve 'datalevin-bench.datalevin '-main)]
        (doseq [mode modes]
          (let [result (str/trim (with-out-str (main mode)))
                milliseconds (Double/parseDouble result)]
            (assert (and (Double/isFinite milliseconds) (not (neg? milliseconds))) mode)
            (spit output
                  (str (pr-str {:mode mode :milliseconds milliseconds :revision revision}) "\n")
                  :append true)
            (println mode milliseconds)))))
  (println "DATASCRIPT-ORIGINAL-TIMING" (count modes))))
