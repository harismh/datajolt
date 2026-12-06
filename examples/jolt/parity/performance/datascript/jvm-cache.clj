(ns datascript-cache-control
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]
            [datalevin.db.read-cache :as rc]
            [datalevin.query :as q]
            [datalevin.query.cache :as qc]
            [datalevin-bench.core :as bench])
  (:import [datalevin.utl LRUCache]))

(def predicate1 '[:find ?e ?s :where [?e :salary ?s] [(> ?s 50000)]])
(def predicate2 '[:find ?e ?s :in $ ?min_s :where [?e :salary ?s] [(> ?s ?min_s)]])

(defn counted-cache [counts layer]
  (proxy [LRUCache] [(if (= layer :index) 512 256)]
    (get [k]
      (let [v (proxy-super get k)]
        (swap! counts update [(if (= layer :index) (first k) layer) (if (nil? v) :miss :hit)] (fnil inc 0))
        v))))

(defn public-call [query db]
  (if (= query predicate1) (d/q query db) (d/q query db 50000)))

(defn stages! [db query expected]
  (let [calls (atom {}) parse (counted-cache calls :parse) plan (counted-cache calls :plan)
        store (.-store db) store-cache (counted-cache calls :index)
        original-cache rc/cache-for-store original-run qc/run-query
        timed (fn []
                (let [t (System/nanoTime) rows (public-call query db)
                      ms (/ (- (System/nanoTime) t) 1e6)]
                  (assert (= expected rows))
                  ms))]
    (assert (= (.capacity (original-cache store)) (.capacity store-cache)))
    (println :index-cache-capacity (.capacity store-cache))
    (with-redefs [rc/cache-for-store (fn [s] (if (identical? s store) store-cache (original-cache s)))
                  qc/run-query (fn [& args]
                                (swap! calls update :execution (fnil inc 0))
                                (apply original-run args))]
      (binding [q/*query-cache* parse q/*plan-cache* plan]
        (doseq [[mode result? store? fresh?]
                [[:original false true false] [:index-off false false false]
                 [:index-off false false false] [:original false true false]
                 [:fresh-parse-plan false true true] [:result-on true true false]]]
          (if store? (.enable store-cache) (.disable store-cache))
          (reset! calls {})
          (let [samples (mapv (fn [_]
                                (when fresh? (.clear parse) (.clear plan))
                                (binding [q/*cache?* result?] (timed))) (range 5))]
            (assert (= (if result? 1 5) (:execution @calls)))
            (assert (= (if result? 4 0) (get @calls [:query-result :hit] 0)))
            (when (= mode :fresh-parse-plan)
              (assert (= 5 (get @calls [:parse :miss]) (get @calls [:plan :miss])
                         (get @calls [:init-tuples :hit]))))
            (println (pr-str {:mode mode :ms samples :counters @calls :rows (count expected)
                              :stored-key-prefixes (frequencies
                                                    (map #(if (sequential? %) (first %) (type %))
                                                         (.keys store-cache)))}))))))
    (.enable store-cache)))

(defn cache-abba! [db query expected]
  (let [store-cache (rc/cache-for-store (.-store db))
        bean (java.lang.management.ManagementFactory/getThreadMXBean)
        tid (.threadId (Thread/currentThread))]
    (.setThreadAllocatedMemoryEnabled ^com.sun.management.ThreadMXBean bean true)
    (binding [q/*cache?* false]
      (dotimes [_ 30] (assert (= expected (public-call query db))))
      (try
        (doseq [enabled? [true false false true]]
          (if enabled? (.enable store-cache) (.disable store-cache))
          (let [obs (mapv
                     (fn [_]
                       (let [start-bytes (.getThreadAllocatedBytes ^com.sun.management.ThreadMXBean bean tid)
                             start (System/nanoTime)
                             rows (public-call query db)
                             micros (/ (- (System/nanoTime) start) 1000.0)
                             bytes (- (.getThreadAllocatedBytes ^com.sun.management.ThreadMXBean bean tid) start-bytes)]
                         (assert (= expected rows)) [micros bytes]))
                     (range 31))]
            (prn {:index-cache-enabled enabled? :calls (count obs) :rows (count expected)
                  :median-us (nth (sort (map first obs)) 15)
                  :median-allocated-bytes (nth (sort (map second obs)) 15)})))
        (finally (.enable store-cache))))))

(defn run! [dir]
  (with-redefs [bench/people20k (edn/read-string (slurp (str dir "/people20k.edn")))]
    (require 'datalevin-bench.datalevin)
    (doseq [[mode v query] [["qpred1" 'db100k-p1 predicate1] ["qpred2" 'db100k-p2 predicate2]]]
      (let [db @(ns-resolve 'datalevin-bench.datalevin v)
            expected (set (edn/read-string (slurp (str dir "/" mode ".edn"))))]
        (assert (= 9997 (count expected)))
        (println mode)
        (stages! db query expected)
        (cache-abba! db query expected)
        (d/close-db db)))
    (println "DATASCRIPT-CACHE-CONTROL-VERIFIED")))
