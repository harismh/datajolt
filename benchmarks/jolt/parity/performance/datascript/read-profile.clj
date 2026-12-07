(ns datascript-read-profile
  (:require [clojure.edn :as edn] [clojure.java.io :as io] [datalevin.core :as d]))

(defn- elapsed [start] (/ (- (System/nanoTime) start) 1e6))

(defn- time-call [f]
  (let [start (System/nanoTime) value (f)]
    [value (elapsed start)]))

(defn- read-definitions [source]
  (with-open [r (java.io.PushbackReader. (io/reader source))]
    (into {}
          (for [form (take-while #(not= ::eof %)
                                 (repeatedly #(read {:eof ::eof :read-cond :allow} r)))
                :when (and (seq? form) (#{'def 'defn 'defn-} (first form)))]
            [(second form) form]))))

(defn- query-call [definition]
  (first (filter #(and (seq? %) (= 'd/q (first %))) (tree-seq coll? seq definition))))

(defn- values-for [people]
  (let [age-frequency (frequencies (map :age people))
        ivans (filterv #(= "Ivan" (:name %)) people)
        ivan-ages (vec (sort (set (map :age ivans))))]
    {:age-domain ivan-ages
     :q5-witness-rows (reduce + (map #(get age-frequency (:age %)) ivans))
     :ivan-rows (count ivans)
     :original-salaries (count people)
     :salaries-over-50000 (count (filter #(> (:salary %) 50000) people))
     :salaries-over-75000 (count (filter #(> (:salary %) 75000) people))}))

(defn- profile-native [query db args]
  (let [execute-var (ns-resolve 'datalevin.jolt.query 'execute-with)
        execute @execute-var
        prepare-var (ns-resolve 'datalevin.jolt.query 'prepare)
        prepare @prepare-var
        expr-var (ns-resolve 'datalevin.jolt.query 'expression-row)
        expr @expr-var
        closure-var (ns-resolve 'datalevin.jolt.query.rules 'transitive-closure)
        closure @closure-var
        materialize-var (ns-resolve 'datalevin.jolt.query.rules 'matrix-edges)
        materialize @materialize-var
        materialization (volatile! nil)
        probe-work (volatile! {})
        prep-work (volatile! [])
        predicates (volatile! {})
        closure-work (volatile! nil)]
    (let [answer
          (with-redefs-fn
            {execute-var
             (fn [form inputs probe estimate]
               (execute form inputs
                        (fn [entity attribute value]
                          (let [candidates (vec (probe entity attribute value))
                                shape [(some? entity) attribute (some? value)]]
                            (vswap! probe-work update shape
                                    (fn [[calls rows]] [(inc (or calls 0)) (+ (or rows 0) (count candidates))]))
                            candidates))
                        estimate))
             prepare-var (fn [form] (let [[out ms] (time-call #(prepare form))]
                                      (vswap! prep-work conj ms)
                                      out))
             expr-var (fn [probe row clause]
                        (let [out (expr probe row clause)]
                          (vswap! predicates update (if out :passed :rejected) (fnil inc 0))
                          out))
             materialize-var (fn [matrix nodes]
                               (let [[out ms] (time-call #(materialize matrix nodes))]
                                 (vreset! materialization {:matrix-domain (count nodes) :rows (count out) :ms ms})
                                 out))
             closure-var (fn [edges goals]
                           (let [[out ms] (time-call #(closure edges goals))]
                             (vreset! closure-work {:edges (count edges)
                                                     :vertices (count (into #{} cat edges))
                                                     :goals goals :rows (count out) :ms ms})
                             out))}
            #(apply d/q query db args))]
      [answer {:probe-calls-and-returned-rows @probe-work :prepare-ms @prep-work
               :predicate-rows @predicates :closure @closure-work :matrix-materialization @materialization}])))

(defn- profile-jvm-wide [query db args]
  (let [var (ns-resolve 'datalevin.rules.eav-specialize 'eval-full-transitive-eav)
        evaluate @var
        stages (volatile! [])
        rows (with-redefs-fn {var (fn [plan args]
                                    (let [[result ms] (time-call #(evaluate plan args))]
                                      (vswap! stages conj {:operator :full-transitive-eav
                                                          :attribute (:attr plan)
                                                          :ms ms :returned? (some? result)})
                                      result))}
               #(apply d/q query db args))]
    (assert (seq @stages))
    [rows @stages]))

(defn- explain [runtime query db args]
  (let [options (if (= runtime :jvm) {:run? true} {})
        report (apply d/explain options query db args)]
    (dissoc report :result)))

(defn profile! [runtime benchmark-source people-file output answers]
  (let [defs (read-definitions benchmark-source)
        _ (doseq [name '[schema in-memory-opts wide-db]]
            (binding [*ns* (the-ns 'datascript-read-profile)] (eval (defs name))))
        schema @(ns-resolve 'datascript-read-profile 'schema)
        options @(ns-resolve 'datascript-read-profile 'in-memory-opts)
        wide @(ns-resolve 'datascript-read-profile 'wide-db)
        people (edn/read-string (slurp people-file))
        {:keys [age-domain] :as inputs} (values-for people)
        query (fn [name] (second (second (query-call (defs name)))))
        rules (second (nth (query-call (defs 'bench-rules)) 3))
        case-list
        [[:qpred1 (query 'qpred1) [] 9997]
         [:qpred2 (query 'qpred2) [50000] 9997]
         [:qpred2-changed (query 'qpred2) [75000] (:salaries-over-75000 inputs)]
         [:q5 (query 'q5) [] 20000]
         [:q5-ages '[:find ?e1 ?l ?a :in $ [?a ...]
                     :where [?e1 :age ?a] [?e1 :last-name ?l]] [age-domain] 20000]
         [:wide-7x3 (query 'bench-rules) [rules] 9886]
         [:wide-7x3-bound '[:find ?e2 :in $ % ?e :where (follows ?e ?e2)] [rules 1] nil]]
        cache-var (when (= runtime :jvm) (ns-resolve 'datalevin.query '*cache?*))
        emit (fn [value] (spit output (str (pr-str value) "\n") :append true)
               (prn (select-keys value [:mode :rows :first-ms :samples-ms])) (flush))
        [people-db people-load-ms] (time-call #(d/db-with (d/empty-db nil schema options) people))
        [wide-db wide-load-ms] (time-call #(wide 7 3))
        profiles (volatile! {})]
    (assert (= 20000 (count people)))
    (let [edges (mapv (juxt :e :v) (d/datoms wide-db :ave :follows))]
      (emit {:runtime runtime :reuse-database true :jvm-result-cache-enabled false
             :people-load-ms people-load-ms :wide-load-ms wide-load-ms
             :people-cardinalities (-> inputs (dissoc :age-domain) (assoc :ivan-age-count (count age-domain)))
             :wide-cardinalities {:edges (count edges) :vertices (count (into #{} cat edges))}}))
    (try
      (let [profile-cases
            (fn []
              (doseq [[mode form args n] case-list]
                (let [db (if (#{:wide-7x3 :wide-7x3-bound} mode) wide-db people-db)
                      eval-query #(apply d/q form db args)
                      [rows first-ms] (time-call eval-query)
                      samples (mapv (fn [_] (let [[another ms] (time-call eval-query)]
                                              (assert (= rows another))
                                              ms)) (range 3))
                      plan (explain runtime form db args)
                      native (when (= runtime :jolt)
                               (let [[again profile] (profile-native form db args)]
                                 (assert (= again rows))
                                 profile))
                      jvm-rule (when (and (= runtime :jvm) (= mode :wide-7x3))
                                 (let [[again profile] (profile-jvm-wide form db args)]
                                   (assert (= again rows))
                                   profile))]
                  (when n (assert (= n (count rows))))
                  (vswap! profiles assoc mode rows)
                  (spit answers (str (pr-str [mode (vec (sort rows))]) "\n") :append true)
                  (emit {:mode mode :rows (count rows) :first-ms first-ms :samples-ms samples
                         :explain plan :native-work native :jvm-rule-work jvm-rule}))))]
        (if cache-var
          (with-bindings {cache-var false} (profile-cases))
          (profile-cases))
        (assert (= (:qpred1 @profiles) (:qpred2 @profiles)))
        (assert (= (:q5 @profiles) (:q5-ages @profiles)))
        (assert (= (:wide-7x3-bound @profiles)
                   (into #{} (comp (filter #(= 1 (first %))) (map #(vector (second %)))) (:wide-7x3 @profiles))))
        (let [salary (first (d/datoms people-db :ave :salary))
              entity (:e salary)
              comparison-base (d/db-with (d/empty-db nil schema options) people)
              changed-db (d/db-with comparison-base [[:db/add entity :salary 100000]])
              form (query 'qpred2)
              check (fn []
                      (let [[new-rows new-ms] (time-call #(d/q form changed-db 50000))
                            [old-rows old-ms] (time-call #(d/q form people-db 50000))]
                        (assert (<= (:v salary) 50000))
                        (assert (= old-rows (:qpred2 @profiles)))
                        (assert (= new-rows (conj old-rows [entity 100000])))
                        (emit {:mode :qpred2-one-write :rows (count new-rows) :changed-eid entity
                               :old-salary (:v salary) :new-ms new-ms :old-ms old-ms
                               :independent-unmodified-db-unchanged true})
                        (spit answers (str (pr-str [:qpred2-one-write (vec (sort new-rows))]) "\n")
                              :append true)))]
          (try
            (if cache-var (with-bindings {cache-var false} (check)) (check))
            (finally (d/close-db changed-db)))))
      (finally (d/close-db wide-db) (d/close-db people-db)))))
