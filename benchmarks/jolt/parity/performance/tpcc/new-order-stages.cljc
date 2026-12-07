(ns new-order-stages
  (:require [datalevin.core :as d] [datalevin-tpcc.txns :as tx]
            [datalevin-tpcc.generate :as gen]
            #?(:jolt [datalevin.jolt.remote-client] :clj [datalevin.protocol]))
  (:import [java.util Random]))

(defn timed! [c input trace? reuse-view?]
  (let [events (atom {})
        observation (fn [label ms]
                      (swap! events update label (fn [[n t]] [(inc (or n 0)) (+ (or t 0) ms)])))
        observe (fn [f label]
                  (fn [& args]
                    (let [start (System/nanoTime) r (apply f args)]
                      (observation label (/ (- (System/nanoTime) start) 1e6)) r)))
        proto #?(:jolt (ns-resolve 'datalevin.jolt.remote-client 'exchange!)
                 :clj (ns-resolve 'datalevin.protocol 'write-message-bf))
        wire @proto
        count-wire #?(:jolt (fn [session msg]
                              ((observe wire [:wire (:op msg)]) session msg))
                      :clj (fn [buffer msg format opts]
                             ((observe wire [:wire (:type msg)]) buffer msg format opts)))
        scope-view (atom nil)
        db d/db transact d/transact!
        read-db (if reuse-view? (fn [tx] (or @scope-view (db tx))) db)
        write (if reuse-view?
                (fn [tx data]
                  (let [report (transact tx data)]
                    (reset! scope-view (:db-after report))
                    report))
                transact)
        tags (if trace?
               {#'d/db (observe read-db :db) #'d/pull (observe d/pull :pull)
                #'d/transact! (observe write :transact) proto count-wire}
               (if reuse-view? {#'d/db read-db #'d/transact! write} {}))
        stamp {(ns-resolve 'datalevin-tpcc.txns 'now-str)
               (constantly "2026-01-01T00:00:00Z")}
        begin (System/nanoTime)
        result (with-redefs-fn (merge stamp tags)
                 (fn [] (tx/new-order! c input)))]
    {:trace? trace? :ms (/ (- (System/nanoTime) begin) 1e6)
     :input input :events @events :result result}))

(defn profile! [uri output & [reuse-view?]]
  (let [c (d/create-conn uri)
        r (Random. 42) opts (merge (gen/run-constants 42 42) {:warehouses 1})
        inputs (vec (repeatedly 6 #(gen/gen-input r opts :new-order)))]
    (try
      (let [results (mapv #(timed! c %1 %2 reuse-view?) inputs [false true true true true false])]
        (doseq [{:keys [input result]} results]
          (assert (= (if (> (:i-id (peek (:ol input))) 100000) :invalid-item :ok) (:status result))))
        (spit output (pr-str results))
        (println "PUBLIC-NEW-ORDER-STAGES-VERIFIED" (count results)))
      (finally (d/close c)))))
