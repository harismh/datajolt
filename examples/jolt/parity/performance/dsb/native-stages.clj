(ns dsb-native-stages
  (:require [datalevin.jolt.columns]
            [datalevin.jolt.transactional-columns]
            [dsb-physical-probe :as probe]))

(defn run-stages! [db manifest rows observations]
  (let [stages (atom {})
        targets [['datalevin.jolt.transactional-columns 'open-txn :open-column-view]
                 ['datalevin.jolt.columns 'execute :ffi-query]
                 ['datalevin.jolt.columns 'close-handle :close]]
        overrides (into {}
                        (map (fn [[n symbol stage]]
                               (let [v (ns-resolve n symbol) raw @v]
                                 [v (fn [& args]
                                      (let [begin (System/nanoTime)]
                                        (try (apply raw args)
                                             (finally
                                               (swap! stages update stage (fnil conj [])
                                                      (/ (- (System/nanoTime) begin) 1e6))))))]))
                             targets))]
    (with-redefs-fn overrides
      #(probe/run! db manifest rows :time 3 ["102-0" "013-1" "072-0" "027-1"]))
    (assert (every? #(= 12 (count (% @stages))) [:open-column-view :ffi-query :close]) @stages)
    (spit observations (pr-str @stages))))
