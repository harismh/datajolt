(ns stock-stage-probe
  (:require [datalevin.core :as d]
            [datalevin-tpcc.txns :as tx]))

(defn measurement [conn threshold trace?]
  (let [events (atom [])
        wrap (fn [f tag]
               (fn [& args]
                 (let [t (System/nanoTime)
                       result (apply f args)
                       ms (/ (- (System/nanoTime) t) 1e6)]
                   (swap! events conj [tag ms (when (= tag :index-range) (count result))])
                   result)))
        db d/db entid d/entid q d/q ir d/index-range
        call (fn [] (tx/stock-level! conn {:w 1 :d 1 :threshold threshold}))
        t (System/nanoTime)
        result (if trace?
                 (with-redefs [d/db (wrap db :db) d/entid (wrap entid :entid)
                               d/q (wrap q :query) d/index-range (wrap ir :index-range)]
                   (call))
                 (call))]
    (assert (= :ok (:status result)))
    {:threshold threshold :trace? trace? :ms (/ (- (System/nanoTime) t) 1e6)
     :events @events :result result}))

(defn profile! [uri out]
  (let [c (d/create-conn uri)]
    (try
      (let [thresholds [15 16 17 15 16 17]
            rows (mapv (fn [[trace? threshold]] (measurement c threshold trace?))
                       (for [trace? [true false true] threshold thresholds] [trace? threshold]))]
        (doseq [[threshold calls] (group-by :threshold rows)]
          (assert (apply = (map :result calls)))
          (when (= threshold 15) (assert (= 14 (:low-stock (:result (first calls)))))))
        (spit out (pr-str rows))
        (println "PUBLIC-STOCK-LEVEL-STAGES-VERIFIED" (count rows)))
      (finally (d/close c)))))
