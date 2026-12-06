(ns stock-operators
  (:require [datalevin.core :as d] [datalevin-tpcc.txns :as tx]))

(defn run! [store out]
  (let [c (d/get-conn store) input {:w 1 :d 1 :threshold 15}
        saved (atom nil) q d/q]
    (try
      #?(:jolt (d/enable-bounded-remote-writes! c))
      (with-redefs [d/q (fn [form db & args]
                          (when (= (count args) 3) (reset! saved [form db args]))
                          (apply q form db args))]
        (assert (= 14 (:low-stock (tx/stock-level! c input)))))
      (let [[form db args] @saved
            _ (assert (= 20 (count (second args))))
            evidence
            #?(:jolt
               (let [cs (atom {}) pv (ns-resolve 'datalevin.core 'native-probe)
                     old @pv]
                 (with-redefs-fn
                   {pv (fn [txn h database cached e a v]
                         (let [rows (old txn h database cached e a v)
                               k [a (boolean (some? e)) (boolean (some? v))]]
                           (swap! cs update k (fn [[calls total]]
                                                [(inc (or calls 0)) (+ (or total 0) (count rows))]))
                           rows))}
                   (fn [] (assert (= 14 (apply q form db args)))))
                 {:probe-work @cs})
               :clj {:explain (apply d/explain {:run? true :intermediate-counts? true} form db args)})]
        (spit out (pr-str (assoc evidence :input input :order-eids (second args)
                                :low-stock (apply q form db args))))
        (println "STOCK-OPERATORS-VERIFIED"))
      (finally (d/close c)))))
