(ns ycsb-point-control
  (:refer-clojure :exclude [run!])
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]
            [datalevin.jolt.remote-wire :as wire]
            [ycsb-bench.workload :as workload])
  (:import [java.io DataOutputStream]
           [java.util Arrays Random]
           [java.util.concurrent CountDownLatch TimeUnit]))

(def records 10000)
(def seed 17)
(def field-options {:field-count 10 :field-length 100})

(defn- schedule [workers requests]
  (mapv (fn [worker]
          (let [rng (Random. (+ seed 999983 (* 1000003 (inc worker))))]
            (mapv (fn [_]
                    (assert (= :read (workload/choose-operation rng (get-in workload/workloads [:c :mix]))))
                    (workload/choose-key rng :zipfian (inc records) records))
                  (range worker requests workers))))
        (range workers)))

(defn- latency [^longs values]
  (Arrays/sort values)
  (into {} (map (fn [[label p]]
                  [label (/ (aget values (dec (int (Math/ceil (* p (alength values)))))) 1e3)]))
        [[:p50-us 0.50] [:p95-us 0.95] [:p99-us 0.99]]))

(defn- pass! [request work keys expected]
  (let [start (CountDownLatch. 1)
        ready (CountDownLatch. (count work))
        jobs (mapv
               (fn [ordinals]
                 (future
                   (let [timings (long-array (count ordinals))]
                     (.countDown ready)
                     (assert (.await start 30 TimeUnit/SECONDS))
                     (dotimes [i (count ordinals)]
                       (let [ordinal (nth ordinals i)
                             t0 (System/nanoTime)
                             found (request (nth keys ordinal))]
                         (aset-long timings i (- (System/nanoTime) t0))
                         (assert (= found (nth expected ordinal)))))
                     timings)))
               work)]
    (try
      (assert (.await ready 30 TimeUnit/SECONDS))
      (finally (.countDown start)))
    (let [t0 (System/nanoTime)
          samples (long-array (mapcat #(seq (deref % 120000 ::timeout)) jobs))
          elapsed (/ (- (System/nanoTime) t0) 1e6)]
      (merge {:requests (alength samples) :wall-ms elapsed :exact-values true}
             (latency samples)))))

(defn- observed! [run]
  (let [read! wire/read!
        write! wire/write!
        depth-var (ns-resolve 'datalevin.jolt.remote-wire 'check-depth)
        depth! @depth-var
        frame-var (ns-resolve 'datalevin.jolt.remote-wire 'write-frame!)
        write-frame! @frame-var
        parse! edn/read-string
        request-start (ThreadLocal.)
        encoding-ns (atom 0)
        parse-ns (atom 0)
        active (atom #{})
        sockets (atom #{})
        peak (atom 0)
        request-bytes (atom 0)
        write-ns (atom 0)
        read-ns (atom 0)
        depth-ns (atom 0)
        response-chars (atom 0)
        calls (atom 0)]
    (let [result
          (with-redefs-fn
            {#'wire/write!
             (fn [{:keys [^DataOutputStream out] :as streams} request]
               (let [begin (System/nanoTime)
                     before (.size out)]
                 (swap! sockets conj out)
                 (let [pending (swap! active conj out)]
                   (swap! peak max (count pending)))
                 (.set request-start (System/nanoTime))
                 (try
                   (write! streams request)
                   (finally
                     (.remove request-start)
                     (swap! write-ns + (- (System/nanoTime) begin))
                     (swap! request-bytes + (- (.size out) before))))))
             #'wire/read!
             (fn [{:keys [out] :as streams}]
               (let [begin (System/nanoTime)]
                 (try (read! streams)
                      (finally
                        (swap! read-ns + (- (System/nanoTime) begin))
                        (swap! active disj out)
                        (swap! calls inc)))))
             frame-var
             (fn [out magic bytes]
               (when-some [begin (.get request-start)]
                 (swap! encoding-ns + (- (System/nanoTime) begin)))
               (write-frame! out magic bytes))
             #'edn/read-string
             (fn [options text]
               (let [begin (System/nanoTime)]
                 (try (parse! options text)
                      (finally (swap! parse-ns + (- (System/nanoTime) begin))))))
             depth-var
             (fn [^String text]
               (let [begin (System/nanoTime)]
                 (try (depth! text)
                      (finally
                        (swap! depth-ns + (- (System/nanoTime) begin))
                        (swap! response-chars + (.length text))))))}
            run)]
      (assert (empty? @active))
      (assert (= @calls (:requests result)))
      (assoc result :distinct-sockets (count @sockets) :peak-in-flight @peak
                    :diagnostics {:request-frame-bytes @request-bytes
                                  :ascii-response-frame-bytes (+ @response-chars (* 8 @calls))
                                  :client-encode-and-write-ms (/ @write-ns 1e6)
                                  :client-request-pre-frame-ms (/ @encoding-ns 1e6)
                                  :client-response-edn-parse-ms (/ @parse-ns 1e6)
                                  :client-wait-read-decode-ms (/ @read-ns 1e6)
                                  :client-depth-check-ms (/ @depth-ns 1e6)}))))

(defn run! [uri output requests diagnostic-count & [diagnostics-only?]]
  (let [keys (mapv workload/application-key (range records))
        values (mapv #(workload/initial-values seed % field-options) (range records))
        write-row (fn [i] [:put (nth keys i) (nth values i)])
        opts {:wal? true :wal-durability-profile :strict}
        emit (fn [x] (spit output (str (pr-str x) "\n") :append true) (prn x) (flush))]
    (with-open [load-handle (d/open-kv uri opts)]
      (d/open-dbi load-handle "records")
      (doseq [batch (partition-all 256 (range records))]
        (d/transact-kv load-handle "records" (mapv write-row batch) :string :data))
      (assert (= records (d/entries load-handle "records"))))
    (doseq [workers [1 8]]
      (with-open [handle (d/open-kv uri (assoc opts :client-opts {:pool-size workers}))]
        (let [reader (d/prepare-get-value handle "records" :string :data)
              gate (Object.)
              read-point #(d/get-value handle "records" % :string :data)
              request {:prepared #(d/execute-prepared reader %)
                       :public read-point
                       :serialized-public #(locking gate (read-point %))}
              keys-by-worker (schedule workers requests)
              diagnostic (schedule workers diagnostic-count)]
          (doseq [path [:prepared :public]]
            (pass! (request path) (schedule workers 512) keys values))
          (when-not diagnostics-only?
            (doseq [[sample path] (map-indexed vector [:prepared :public :public :prepared])]
              (emit (assoc (pass! (request path) keys-by-worker keys values)
                           :mode :uninstrumented :arm path :workers workers :sample sample))))
          (when (and diagnostics-only? (= workers 8))
            (doseq [[sample path] (map-indexed vector [:serialized-public :public :public :serialized-public])]
              (emit (assoc (pass! (request path) keys-by-worker keys values)
                           :mode :serialization-control :arm path :workers workers :sample sample))))
          (doseq [path (if (and diagnostics-only? (= workers 8))
                         [:prepared :public :serialized-public]
                         [:prepared :public])]
            (emit (assoc (observed! #(pass! (request path) diagnostic keys values))
                         :mode :diagnostic :arm path :workers workers))))))))
