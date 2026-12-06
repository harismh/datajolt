(ns strict-group-profile
  (:refer-clojure :exclude [run!])
  (:require [clojure.java.io :as io]
            [datalevin.core :as d]
            [datalevin-bench.core :as bench]
            [datalevin-bench.harness :as harness])
  (:import [java.util Random]))

(def seed 42)
(def initial-count 512)

(defn- original [name]
  @(ns-resolve 'datalevin-bench.core name))

(defn- seed-people []
  (let [next-person ((original 'pure-person-generator) seed)]
    (vec (repeatedly initial-count next-person))))

(defn- expected-people [writes initial]
  (let [slots (Random. (inc seed))
        key-slot (original 'random-key)
        version ((original 'person-update-generator) seed)]
    (into (into {} (map (juxt :person-id (original 'person-value))) initial)
          (map (juxt :person-id (original 'person-value)))
          (repeatedly writes #(version (key-slot slots (* 2 initial-count)))))))

(defn- open-store [api path]
  (if (= api :kv)
    (d/open-kv path ((original 'store-opts) true :strict))
    (d/get-conn path (original 'person-schema) ((original 'datalog-opts) true :strict))))

(defn- close-store! [api handle]
  ((if (= api :kv) d/close-kv d/close) handle))

(defn- initial-load! [api path initial]
  (let [handle (open-store api path)]
    (try
      (if (= api :kv)
        (do
          (d/open-dbi handle bench/max-write-dbi)
          (d/transact-kv handle bench/max-write-dbi
                         (mapv (fn [p] [:put (:person-id p) ((original 'person-value) p)]) initial)
                         :string :data))
        (d/transact! handle (mapv (original 'datalog-person) initial)))
      (finally (close-store! api handle)))))

(defn- reopened [api path]
  (let [handle (open-store api path)]
    (try
      (if (= api :kv)
        (into {} (d/get-range handle bench/max-write-dbi [:all] :string :data))
        (into {}
              (map (fn [[id name family age]] [id {:first-name name :last-name family :age age}]))
              (d/q '[:find ?id ?first ?last ?age
                     :where [?e :person/id ?id] [?e :person/first-name ?first]
                            [?e :person/last-name ?last] [?e :person/age ?age]]
                   (d/db handle))))
      (finally (close-store! api handle)))))

(defn- capture-context [api path]
  (let [handle (volatile! nil)
        open-var (if (= api :kv) #'d/open-kv #'d/get-conn)
        open @open-var
        kind ((original 'task-info) (if (= api :kv) "kv-async-wal" "dl-async-wal"))
        context (with-redefs-fn
                  {open-var (fn [& args] (vreset! handle (apply open args)))}
                  #((original 'open-mixed-context) kind path :strict initial-count seed))]
    [context @handle]))

(defn- watermarks [api handle]
  (select-keys (d/txlog-watermarks (if (= api :kv) handle (d/datalog-kv handle)))
               [:wal? :write-path-enabled? :durability-profile :sync-mode
                :last-appended-lsn :last-committed-lsn :last-applied-lsn :last-durable-lsn]))

(defn- wrap [namespace symbol observe]
  (let [var (ns-resolve namespace symbol)
        original @var]
    [var (fn [& args]
           (let [result (apply original args)]
             (observe args result)
             result))]))

(defn- account! [statistics key]
  (swap! statistics update key (fnil inc 0)))

(defn- group! [statistics key size]
  (swap! statistics update-in [key size] (fnil inc 0)))

(defn- native-trace [statistics call]
  (with-redefs-fn
    (into {}
          [(wrap 'datalevin.jolt.lmdb 'commit-txn
                 (fn [_ result] (when (zero? result) (account! statistics :native-commits))))
           (wrap 'datalevin.jolt.wal 'append-record!
                 (fn [[_ lsn body] _]
                   (swap! statistics update :append-lsns (fnil conj []) lsn)
                   (swap! statistics update :wal-body-bytes (fnil + 0) (alength ^bytes body))))
           (wrap 'datalevin.jolt.wal-file 'flush!
                 (fn [_ _] (account! statistics :explicit-segment-forces)))])
    call))

(defn- jvm-trace [statistics api call]
  (let [observe! @(requiring-resolve 'datalevin.tx-group.phase/observe!)
        count-batch @(requiring-resolve 'datalevin.tx-group.batch/batch-count)
        detach (observe!
                 (fn [event context]
                   (when (#{:wal-complete :native-committed :joint-publication} event)
                     (group! statistics :publishing-phases event))
                   (when (= :native-committed event)
                     (group! statistics :native-commit-descriptor-sizes (count-batch context)))))
        async-hook (if (= api :kv) ['datalevin.lmdb 'kv-tx-combine]
                                   ['datalevin.conn 'dl-tx-combine])]
    (try
      (with-redefs-fn
        (into {}
              [(apply wrap (conj async-hook
                                 (fn [[requests] _] (group! statistics :async-combine-sizes (count requests)))))
               (wrap 'datalevin.txlog 'begin-prepared-group!
                     (fn [args _]
                       (when (= 6 (count args))
                         (let [[state lsn bodies _ _ requests] args]
                           (group! statistics :wal-body-group-sizes (count bodies))
                           (group! statistics :wal-group-request-weights requests)
                           (group! statistics :sync-on-write (boolean (:sync-on-write? state)))
                           (swap! statistics update :append-first-lsns (fnil conj []) lsn)))))
               (wrap 'datalevin.txlog 'force-segment!
                     (fn [_ _] (account! statistics :explicit-segment-forces)))])
        call)
      (finally (detach)))))

(defn- lsn-summary [stats key]
  (if-let [values (seq (get stats key))]
    (assoc stats key {:count (count values) :first (apply min values) :last (apply max values)})
    stats))

(defn- run-case [runtime api root label requests limit trace? initial expected]
  (let [path (str (io/file root (str (name api) "-" label)))
        _ (initial-load! api path initial)
        [context handle] (capture-context api path)
        statistical (atom {:explicit-segment-forces 0})
        active (atom 0)
        peak (atom 0)
        callback-count (atom 0)
        submit (:tx-fn context)
        tx-fn (if-not trace? submit
                (fn [txs callback]
                  (let [n (swap! active inc)]
                    (swap! peak max n)
                    (submit txs (fn [result]
                                  (swap! active dec)
                                  (swap! callback-count inc)
                                  (if (= api :kv)
                                    (group! statistical :callback-status result)
                                    (group! statistical :callback-tx-datom-counts (count (:tx-data result))))
                                  (callback result))))))
        invoke #(harness/run-benchmark!
                  {:total-writes requests :batch-size 1 :threads 1 :async? true :in-flight limit
                   :report-every 0 :completion-timeout-ms 600000
                   :tx-fn tx-fn :add-fn (:add-fn context)})
        [before after result]
        (try
          (let [before (watermarks api handle)
                result (if-not trace? (invoke)
                         (case runtime
                           :jolt (native-trace statistical invoke)
                           :jvm (jvm-trace statistical api invoke)))
                after (watermarks api handle)]
            ((:verify! context))
            [before after result])
          (finally ((:close! context))))
        actual (reopened api path)]
    (assert (= requests (:writes result) (:requests result)))
    (assert (= (:last-committed-lsn after) (:last-durable-lsn after)))
    (assert (= expected actual))
    (when trace? (assert (= requests @callback-count)))
    {:api api :label label :runtime runtime :requests requests :initial-rows initial-count
     :in-flight-limit limit :observed-peak-in-flight (when trace? @peak)
     :callbacks (if trace? @callback-count (:requests result))
     :trace? trace? :original-mixed-read-before-write true
     :elapsed-seconds (:elapsed-seconds result) :call-latency (:call-latency result)
     :completion-latency (:completion-latency result)
     :before before :after after
     :committed-lsn-delta (- (:last-committed-lsn after) (:last-committed-lsn before))
     :reopened-rows (count actual) :exact-reopened-fields true
     :trace (when trace?
              (-> @statistical (lsn-summary :append-lsns) (lsn-summary :append-first-lsns)))}))

(defn run! [runtime root requests apis]
  ((original 'ensure-native-wal-sync-path!) {:name "strict-mixed" :wal? true :kind :kv})
  (let [initial (seed-people)
        expected (expected-people requests initial)
        emit (fn [receipt]
               (spit (io/file root "results.ednl") (str (pr-str receipt) "\n") :append true)
               (prn receipt)
               (flush))]
    (spit (io/file root "expected.edn") (pr-str (into (sorted-map) expected)))
    (doseq [api apis
            [label limit trace?] [["one-1" 1 false] ["bounded-1" bench/in-flight false]
                                  ["bounded-2" bench/in-flight false] ["one-2" 1 false]
                                  ["one-trace" 1 true] ["bounded-trace" bench/in-flight true]]]
      (emit (run-case runtime api root label requests limit trace? initial expected)))))
