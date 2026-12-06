(require '[ycsb-bench.workload :as workload]
         '[clojure.java.io :as io])
(import '[java.util Random] '[java.io BufferedWriter])

(defn emit! [^BufferedWriter output line]
  (.write output ^String line)
  (.newLine output))

(defn request [space ^Random rng sampler distribution scan-length options mix]
  (let [operation (workload/choose-operation rng mix)]
    (if (= :insert operation)
      (let [id (workload/reserve-key! space)
            values (workload/record-values rng options)]
        (workload/acknowledge-key! space id)
        (into [operation (workload/application-key id)] values))
      (let [id (workload/choose-key rng distribution sampler (:visible @space))
            key (workload/application-key id)]
        (case operation
          :read [operation key]
          (:update :rmw) [operation key (.nextInt rng (:field-count options))
                          (workload/random-value rng (:field-length options))]
          :scan [operation key (inc (.nextInt rng scan-length))])))))

(defn stream! [output seed name threads phase operations order]
  (let [{:keys [mix distribution]} (workload/workloads name)
        records 10000
        space (workload/keyspace records)
        insert-percent (or (second (first (filter #(= :insert (first %)) mix))) 0)
        sampler (case distribution
                  :zipfian (inc (+ records (quot (* operations insert-percent 2) 100)))
                  :latest (workload/zipf-cdf (+ records operations))
                  :uniform nil)
        generators (mapv (fn [worker]
                           (Random. (unchecked-add (long seed)
                                      (+ (* 1000003 (inc worker))
                                         (if (= phase :warmup) 0 999983)))))
                         (range threads))
        workers (if (= order "reverse") (reverse (range threads)) (range threads))
        options {:field-count 10 :field-length 100}]
    (doseq [round (range (quot (+ operations (dec threads)) threads))
            worker workers
            :let [index (+ (* round threads) worker)]
            :when (< index operations)]
      (let [input (request space (nth generators worker) sampler distribution 100 options mix)]
        (emit! output (pr-str [seed name threads phase worker index input]))))))

(let [[target order & seeds] *command-line-args*]
  (assert (#{"forward" "reverse"} order))
  (with-open [output (io/writer target :encoding "UTF-8")]
    (doseq [seed (map parse-long seeds)
            name [:a :b :c :d :e :f]
            threads [1 8]
            [phase operations] [[:warmup 20000] [:measured 100000]]]
      (stream! output seed name threads phase operations order))))
