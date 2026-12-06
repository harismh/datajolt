(ns openrulebench-full-replay
  (:refer-clojure :exclude [run!])
  (:require [openrulebench.core :as benchmark]
            [openrulebench.datalevin :as datalevin]
            [openrulebench.runner :as runner]))

(defn run! [out log]
  (let [specs runner/all-benchmarks
        calls (volatile! 0)
        measure (fn [s]
                  (let [result (datalevin/run-benchmark s)]
                    (vswap! calls inc)
                    (spit log (str (pr-str (select-keys result [:benchmark :status :time-ms :input-digest
                                                                 :base-fact-count :result-count :error])) "\n")
                          :append true)
                    result))
        result (benchmark/run-system-cli! "datalevin" specs measure
                 (into ["--warmup" "1" "--iterations" "1" "--output" out] specs))]
    (assert (= 42 (count specs) (count (:results result))))
    (assert (= 84 @calls))
    (assert (zero? (:exit-code result)))
    (println "OPENRULEBENCH-ORIGINAL-FULL" (count specs) @calls)))
