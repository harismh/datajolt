(ns openrulebench-bound-profile
  (:require [datalevin.core :as d]
            [openrulebench.core :as bench]
            [openrulebench.datalevin :as backend]))

(defn- milliseconds [start]
  (/ (- (System/nanoTime) start) 1e6))

(defn- timed [f]
  (let [start (System/nanoTime)
        result (f)]
    [result (milliseconds start)]))

(defn- lookup [db direction entity]
  (if (= direction :bf)
    (d/datoms db :eav entity :edge)
    (d/datoms db :ave :edge entity)))

(defn- traverse [db direction seed]
  (let [endpoint (if (= direction :bf) :v :e)]
    (loop [queue [seed] pending #{seed} closure #{} position 0 edges 0]
      (if (= position (count queue))
        {:visible closure :nodes (count closure) :probes position :edges edges}
        (let [rows (vec (lookup db direction (nth queue position)))
              seen (into #{} (map endpoint) rows)
              new (remove pending seen)]
          (recur (into queue new) (into pending new) (into closure seen)
                 (inc position) (+ edges (count rows))))))))

(defn- profile-rules [db direction seed]
  (let [lookup-var #(ns-resolve 'datalevin.jolt.query.rules %)
        branch (lookup-var 'run-branch)
        closure (lookup-var 'transitive-closure)
        goal (lookup-var 'goal-closure)
        reachable (lookup-var 'reachable)
        stages (atom [])
        wrap (fn [sym v]
               (let [f @v]
                 (fn [& args]
                   (let [[value elapsed] (timed #(apply f args))]
                     (swap! stages conj {:stage sym :milliseconds elapsed :rows (count value)})
                     value))))
        run-branch @branch
        probes (atom {})]
    (with-redefs-fn
      {branch (fn [branch probe relations indexes delta delta-indexes]
                (let [[value elapsed]
                      (timed #(run-branch branch
                                          (fn [e a v]
                                            (swap! probes update [(some? e) a (some? v)] (fnil inc 0))
                                            (probe e a v))
                                          relations indexes delta delta-indexes))]
                  (swap! stages conj {:stage :base-relation :milliseconds elapsed :rows (count value)})
                  value))
       closure (wrap :closure closure)
       goal (wrap :goal-closure goal)
       reachable (wrap :reachable reachable)}
      #(let [[rows elapsed] (timed (fn [] (backend/run-tc-query db direction seed)))]
         {:rows rows :milliseconds elapsed :stages @stages :base-probe-calls @probes}))))

(defn run! [runtime output]
  (let [task (bench/require-benchmark-task "tc:500k-cyclic-bf")
        seed (:bound-value task)
        [data generation] (timed #(bench/generate-task-data task))
        digest (bench/task-data-digest task data)
        emit (fn [value] (spit output (str (pr-str value) "\n") :append true) (prn value) (flush))
        [conn load-ms] (timed #(backend/create-tc-db data))]
    (try
      (let [db (d/db conn)
            [_ analyze-ms] (timed #(d/analyze db))
            query (fn [direction] (backend/run-tc-query db direction seed))
            cache-var (when (= runtime :jvm) (ns-resolve 'datalevin.query '*cache?*))
            run-query (fn [direction]
                        (if cache-var
                          (with-bindings {cache-var false} (query direction))
                          (query direction)))]
        (assert (= 500000 (bench/task-base-fact-count task data)))
        (assert (= "3051cf128f4547bf0fab68c3be68a6bfdd9a31628cd8f7e1040498835213bd42" digest))
        (emit {:runtime runtime :task (:spec task) :input-digest digest :input (:input-profile task)
               :seed seed :base-facts (count data) :generation-ms generation :load-ms load-ms
               :analyze-ms analyze-ms :same-warmed-db true :jvm-result-cache-disabled (= runtime :jvm)})
        (System/gc)
        (doseq [[direction phase] [[:bf :warmup] [:bf :repeat] [:fb :control]]]
          (let [[rows elapsed] (timed #(run-query direction))
                [index-control index-ms] (timed #(traverse db direction seed))
                answer (set (map first rows))]
            (assert (= 2000 (count answer)))
            (assert (= answer (:visible index-control)))
            (emit {:direction direction :phase phase :rows (count rows) :query-ms elapsed
                   :seed-degree (count (lookup db direction seed))
                   :indexed-traversal (assoc (dissoc index-control :visible) :milliseconds index-ms)})))
        (case runtime
          :jolt
          (let [{:keys [rows] :as profile} (profile-rules db :bf seed)]
            (assert (= 2000 (count rows)))
            (emit (assoc (dissoc profile :rows) :direction :bf :phase :instrumented :rows (count rows))))
          :jvm
          (let [explain (ns-resolve 'datalevin.query 'explain)
                plan (explain {:run? true}
                              '[:find ?b :in $ % ?bound :where (tc ?bound ?b)]
                              db backend/tc-rules seed)]
            (emit {:direction :bf :phase :explain :plan (dissoc plan :result)}))))
      (finally (d/close conn)))))
