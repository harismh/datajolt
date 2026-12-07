(ns datalevin-jolt.freeze-people
  "Generate the shared DataScript benchmark input.

  clojure -M freeze_people.clj /path/to/upstream /path/to/people20k.edn"
  (:require [clojure.java.io :as io])
  (:import [java.util ArrayList Collection Collections Random]))

(defn freeze-people! [upstream output]
  (let [rng (Random. 42)
        source (io/file upstream "benchmarks/datascript-bench/src/datalevin_bench/core.cljc")]
    ;; The source draws random attributes and then shuffles the realized people.
    ;; Seed both steps so other engines can replay the same IDs and insertion order.
    (with-redefs [rand-int (fn [n] (.nextInt rng n))
                  rand-nth (fn [xs] (nth xs (.nextInt rng (count xs))))
                  shuffle (fn [xs]
                            (let [copy (ArrayList. ^Collection (vec xs))]
                              (Collections/shuffle copy rng)
                              (vec copy)))]
      (load-file (.getPath source)))
    (let [people @(ns-resolve 'datalevin-bench.core 'people20k)]
      (assert (= 20000 (count people) (count (set (map :db/id people)))))
      (with-open [w (io/writer output)]
        (binding [*out* w *print-length* nil *print-level* nil]
          (prn people))))))

(when (seq *command-line-args*)
  (let [[upstream output & more] *command-line-args*]
    (when (or (nil? output) (seq more))
      (throw (ex-info "Expected the upstream checkout and the output EDN path" {})))
    (freeze-people! upstream output)))
