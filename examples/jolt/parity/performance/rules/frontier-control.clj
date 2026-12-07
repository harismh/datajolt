(ns openrulebench-frontier-control
  (:require [datalevin.jolt.query.rules :as rules]
            [openrulebench.core :as bench]))

(defn- queued-reachable [adj seed]
  (loop [queue [seed] expanded #{seed} answer #{} offset 0 edges 0]
    (if (= offset (count queue))
      {:answer answer :queue-count offset :edge-visits edges}
      (let [destinations (get adj (nth queue offset))
            new (remove expanded destinations)]
        (recur (into queue new)
               (into expanded new)
               (into answer destinations)
               (inc offset)
               (+ edges (count destinations)))))))

(defn run-control! [output]
  (let [task (bench/require-benchmark-task "tc:500k-cyclic-bf")
        edges (bench/generate-task-data task)
        adjacency (reduce (fn [m [from to]] (update m from (fnil conj #{}) to)) {} edges)
        seed (:bound-value task)
        legacy @(ns-resolve 'datalevin.jolt.query.rules 'reachable)
        expected (volatile! nil)]
    (assert (= "3051cf128f4547bf0fab68c3be68a6bfdd9a31628cd8f7e1040498835213bd42"
               (bench/task-data-digest task edges)))
    (doseq [mode [:legacy :eager :eager :legacy]]
      (let [start (System/nanoTime)
            result (case mode :legacy {:answer (legacy adjacency seed)}
                              :eager (queued-reachable adjacency seed))
            elapsed (/ (- (System/nanoTime) start) 1e6)
            answer (:answer result)
            row (assoc (dissoc result :answer) :mode mode :rows (count answer) :milliseconds elapsed)]
        (assert (= 2000 (count answer)))
        (if-some [reference @expected] (assert (= reference answer)) (vreset! expected answer))
        (spit output (str (pr-str row) "\n") :append true)
        (prn row)
        (flush)))))
