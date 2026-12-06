(ns ycsb-socket-probe
  (:require [ycsb-bench.runner :as runner]
            #?(:jolt [datalevin.jolt.remote-client] :clj [datalevin.protocol :as protocol])))

(defn run-check! [output records warmup ops]
  (let [options (runner/options {:system :datalevin :api :kv :mode :remote :workload :c
                                 :client-counts [8] :seed 17 :records records :warmup warmup
                                 :ops ops :durability :strict})
        [config] (runner/cases options)
        observed (atom {})
        measure (fn [db space sampler opts phase n]
                  (let [state (atom {:active 0 :peak 0 :total 0 :per-socket {} :wire-op {}})
                        enter (fn [s op]
                                (swap! state (fn [m] (let [m (-> m (update :active inc) (update :total inc)
                                                                 (update-in [:per-socket s] (fnil inc 0))
                                                                 (update-in [:wire-op op] (fnil inc 0)))]
                                                       (update m :peak max (:active m))))))
                        leave (fn [] (swap! state update :active dec))
                        hooks #?(:jolt
                                 (let [var (ns-resolve 'datalevin.jolt.remote-client 'exchange!)
                                       original @var]
                                   {var (fn [session msg]
                                          (enter (.getLocalPort (.-socket session)) (:op msg))
                                          (try (original session msg) (finally (leave))))})
                                 :clj
                                 (let [send protocol/write-message-growing! receive protocol/receive-ch!]
                                   {#'protocol/write-message-growing!
                                    (fn [ch & args]
                                      (enter (str (.getLocalAddress ch)) (:type (second args)))
                                      (apply send ch args))
                                    #'protocol/receive-ch!
                                    (fn [& args] (try (apply receive args) (finally (leave))))}))
                        result (with-redefs-fn hooks #(runner/run-phase! db space sampler opts phase n))]
                    (assert (pos? (:total @state)) "No wire hooks fired; disable JVM direct linking in the diagnostic client")
                    (assert (zero? (:active @state)) @state)
                    (swap! observed assoc phase @state)
                    result))
        r (runner/run-case! config {:run-phase measure})]
    (assert (= :passed (get-in r [:validation :status]) (get-in r [:warmup :validation :status])))
    (assert (= [warmup ops] (mapv #(get-in r [% :operations]) [:warmup :measured])))
    (spit output (pr-str {:config (select-keys options [:seed :records :warmup :ops :client-counts])
                          :work @observed :client-topology (get-in r [:storage :client-topology])}))
    (println "YCSB-C-SOCKETS" @observed)))
