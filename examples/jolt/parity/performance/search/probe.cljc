(ns search-cost-probe
  (:require [clojure.java.io :as io] [datalevin.core :as d]
            #?(:jolt [datalevin.jolt.search] :clj [datalevin.search])))

#?(:jolt nil
   :clj (defn- allocated-bytes []
     (let [^com.sun.management.ThreadMXBean bean (java.lang.management.ManagementFactory/getThreadMXBean)]
       (.getCurrentThreadAllocatedBytes bean))))

(defn run-probe! [directory query-file output]
  (let [texts (with-open [reader (io/reader query-file)] (vec (take 80 (line-seq reader))))
        cases [["first-80" texts]
               ["replayed-80" texts]
               ["repeated-hot" (repeat 80 "how to be a good kisser")]]
        counters (atom {})
        bump! (fn [k n] (swap! counters update k (fnil + 0) n))
        hooks #?(:jolt [['datalevin.jolt.search 'block-rows :decoded-blocks]
                        ['datalevin.jolt.search 'posting-rows :posting-lazy-sequences]
                        ['datalevin.jolt.wand 'rank :rank]]
                 :clj [['datalevin.search 'raw-search-results :raw-ranked-misses]
                       ['datalevin.search 'get-term-info :term-lookups]])
        overrides (into {} (map (fn [[n name k]]
                                  (let [v (ns-resolve n name) raw @v]
                                    [v (fn [& args]
                                         (bump! k 1)
                                         (when (= k :decoded-blocks)
                                           (bump! :posting-triples (quot (alength (first args)) 12)))
                                         (apply raw args))]))
                                hooks))
        db (d/open-kv directory)]
    (try
      (doseq [trace? [false true]]
        (let [engine (d/new-search-engine db)
              evaluate (fn []
                         (doseq [[label inputs] cases]
                           (reset! counters {})
                           (let [allocated #?(:jolt nil :clj (allocated-bytes))
                                 start (System/nanoTime)
                                 rows (mapv #(vec (d/search engine %)) inputs)
                                 ms (/ (- (System/nanoTime) start) 1e6)]
                             (assert (= 80 (count rows)))
                             (spit output (str (pr-str {:label label :observed trace? :ms ms
                                                       :rows rows :work @counters
                                                       :jvm-thread-allocation-bytes #?(:jolt nil :clj (- (allocated-bytes) allocated))}) "\n") :append true))))]
          (if trace? (with-redefs-fn overrides evaluate) (evaluate))))
      (finally (d/close-kv db)))))
