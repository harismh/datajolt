(require '[clojure.edn :as edn] '[clojure.java.io :as io] '[datalevin.core :as d]
         '[clojure.test :as t] '[datalevin-tpcds.query-test :as dsb] '[datalevin-tpch.queries :as h]
         '[datalevin-tpcc.schema :as tpcc] '[math-bench.core :as m] '[openrulebench.core :as oc]
         '[openrulebench.data :as od] '[openrulebench.datalevin :as ob])

(def root (System/getenv "PARITY_UPSTREAM"))
(def stage (System/getenv "PARITY_STAGE"))
(defn definitions [file]
  (with-open [r (java.io.PushbackReader. (io/reader (io/file root "benchmarks" file)))]
    (into {} (for [f (take-while #(not= ::eof %) (repeatedly #(read {:eof ::eof :read-cond :allow} r)))
                   :when (and (seq? f) (#{'def 'defn 'defn-} (first f)))]
               [(second f) f]))))
(defn query-in [f] (->> (tree-seq coll? seq f)
                         (filter #(and (seq? %) (= 'd/q (first %)))) first second second))
(defn query-def [defs sym] (second (last (defs sym))))
(defn result [label q args] {:id label :query q :arguments args})

(def ds (definitions "datascript-bench/src/datalevin_bench/datalevin.cljc"))
(def math (definitions "math-bench/src/datalevin_bench/core.clj"))
(def write-defs (definitions "write-bench/src/datalevin_bench/core.clj"))
(def access (definitions "access-path-bench/src/access_path_bench/core.clj"))
(def groups
  [{:id "datascript" :schema (last (ds 'schema))
    :facts [{:db/id 1 :name "Ivan" :last-name "Able" :age 40 :salary 60000 :sex :male :follows [2]}
            {:db/id 2 :name "Ivan" :last-name "Baker" :age 27 :salary 50000 :sex :female :follows [3]}
            {:db/id 3 :name "Lin" :last-name "Chen" :age 40 :salary 80000 :sex :male}]
    :cases (conj (mapv #(result (name %) (query-in (ds %)) (if (= % 'qpred2) [50000] []))
                       '[q1 q2 q2-switch q3 q4 q5 qpred1 qpred2])
                 (result "bench-rules" (query-in (ds 'bench-rules))
                         [(->> (tree-seq coll? seq (ds 'bench-rules))
                               (filter #(and (seq? %) (= 'd/q (first %)))) first last second)]))}
   {:id "math" :schema (last (math 'schema))
    :facts [{:db/id 1 :person/name "Ancestor" :person/advised [102]}
            {:db/id 2 :person/name "Advisor" :person/advised [103]}
            {:db/id 3 :person/name "David Scott Warren"}
            {:db/id 101 :dissertation/cid 1 :dissertation/univ "U" :dissertation/area "A"}
            {:db/id 102 :dissertation/cid 2 :dissertation/univ "U" :dissertation/area "B"}
            {:db/id 103 :dissertation/cid 3 :dissertation/univ "U" :dissertation/area "C"}]
    :cases (mapv (fn [i rules] (result (str "q" i) (query-in (math (symbol (str "run-q" i)))) [rules]))
                 [1 2 3 4] [m/rule-q1 m/rule-q2 m/rule-q3 m/rule-q4])}
   {:id "write" :schema (last (write-defs 'person-schema))
    :facts [{:db/id 1 :person/id "p1" :person/first-name "Ana" :person/last-name "West" :person/age 27}
            {:db/id 2 :person/id "p2" :person/first-name "Bo" :person/last-name "East" :person/age 42}]
    :cases (mapv #(result (name %) (query-def write-defs %) (if (= % 'datalog-mixed-person-query) ["p1"] []))
                 '[datalog-mixed-person-query datalog-id-count-query datalog-age-count-query
                   datalog-first-name-count-query datalog-last-name-count-query])}
   {:id "access" :schema (select-keys (last (access 'schema)) [:bench/keep :bench/tag :bench/rank])
    :facts (vec (for [i (range 1 14)] {:db/id i :bench/keep true :bench/rank i :bench/tag ["tag"]}))
    :cases [(result "ave-query" (query-def access 'ave-query) [13])
            (assoc (result "control-query" (query-def access 'control-query) []) :unordered-window true)]}])

(defn rule-case [family pred binding]
  (let [args (with-redefs [d/q (fn [q _ & args] [q args])]
               (case family
                 :tc (ob/run-tc-query nil binding 1)
                 :sg (ob/run-sg-query nil binding 1)
                 :join1 (ob/run-join1-query nil pred binding 1)))]
    (apply result (str (name pred) "-" (name binding)) args)))

(defn rule-group [family shape positive?]
  (let [preds (if (= family :join1) [:a :b1 :b2] [family])
        spec #(str (name family) ":tiny-" (name (if (= family :join1) %1 (or shape :cyclic))) "-" (name %2))
        task (oc/require-benchmark-task (spec (first preds) :ff))
        data (oc/generate-task-data task)
        facts (({:tc od/edges->datoms :sg od/sg->datoms :join1 od/join1->datoms} family) data)
        positive (case family
                   :tc [{:db/id 1 :edge [2]} {:db/id 2 :edge [3]} {:db/id 3 :edge [1]}]
                   :sg [{:db/id 1 :sib [2] :par [1]} {:db/id 2 :sib [1] :par [2]} {:db/id 3 :par [1]}]
                   :join1 (mapv #(zipmap [:db/id :d1 :d2 :c2 :c3 :c4] [% % % % % %]) [1 2]))]
    {:id (str (name family) "-" (if positive? "positive" (name (or shape :tiny))))
     :schema ({:tc ob/tc-schema :sg ob/sg-schema :join1 ob/join1-schema} family)
     :facts (if positive? positive facts)
     :cases (vec (for [p preds b [:ff :bf :fb]]
                   (cond-> (rule-case family p b)
                     (not positive?) (assoc :independent-count (oc/expected-result-count (spec p b))))))}))

(defn kind [query]
  (cond (or (and (map? query) (contains? query :order-by))
            (and (vector? query) (some #{:order-by} query))) :ordered
        (and (map? query) (vector? (first (:find query)))) :tuple
        :else :unordered))
(defn normalize [rows q] (if (and (coll? rows) (= :unordered (kind q))) (vec (sort rows)) rows))

;; Run the original JVM tests, recording the database inputs and Datalog values
;; they actually sent to the public API. Keep the tests' own SQL-level assertions.
(defn dsb-case [id test-var]
  (let [create d/empty-db fill d/fill-db ask d/q
        schema (atom nil) facts (atom nil) cases (atom [])]
    (binding [t/*report-counters* (ref t/*initial-report-counters*)]
      (with-redefs [d/empty-db (fn [path shape] (reset! schema shape) (create path shape))
                    d/fill-db (fn [db tx]
                                (let [ops (vec tx)]
                                  (reset! facts (mapv (fn [x] [:db/add (:e x) (:a x) (:v x)]) ops))
                                  (fill db ops)))
                    d/q (fn [query db]
                          (let [rows (ask query db)]
                            (swap! cases conj (assoc (result (str "datalog-" (inc (count @cases))) query [])
                                                     :jvm (normalize rows query)
                                                     :kind (kind query)))
                            rows))]
        (t/test-var test-var))
      (assert (zero? (+ (:fail @t/*report-counters*) (:error @t/*report-counters*)))))
    (assert (and @schema @facts (seq @cases)))
    {:id id :schema @schema :facts @facts :cases @cases}))

(def ycsb-defs (definitions "ycsb-bench/src/ycsb_bench/store.clj"))
;; Both functions are plain query constructors. Evaluating only those two
;; original definitions avoids loading the unrelated KV/server workers.
(doseq [s '[point-query scan-query]] (eval (ycsb-defs s)))
(defn ycsb-group [full-schema?]
  (let [attrs [:ycsb/field0 :ycsb/field1]
        queries [(result "point" (point-query attrs) ["b"]) (result "scan" (scan-query attrs) ["b" 2])]]
    {:id (if full-schema? "ycsb-original-schema" "ycsb-string-only")
     :schema (if full-schema? (merge (last (ycsb-defs 'application-key-schema))
                                      (zipmap attrs (repeat {:db/valueType :db.type/string :db/noindex true})))
                 (zipmap (conj attrs :ycsb/key) (repeat {:db/valueType :db.type/string})))
     :facts (mapv (fn [i k] {:db/id i :ycsb/key k :ycsb/field0 (str k "0") :ycsb/field1 (str k "1")}) [1 2 3] ["a" "b" "c"])
     :cases queries}))
(def tpch-q6
  {:id "tpch-q6"
   :schema {:lineitem/shipdate {:db/valueType :db.type/string}
            :lineitem/quantity {:db/valueType :db.type/long}
            :lineitem/discount {:db/valueType :db.type/double}
            :lineitem/extendedprice {:db/valueType :db.type/double}}
   :facts [{:db/id 1 :lineitem/shipdate "1994-03-15" :lineitem/quantity 3
            :lineitem/discount 0.06 :lineitem/extendedprice 200.0}]
   :cases [(result "q6" (h/datalog 6) [])]})

(def tpcc-warehouse
  {:id "tpcc-warehouse" :schema tpcc/schema
   :facts [{:db/id 1 :warehouse/id 1 :warehouse/tax 0.1}]
   :cases [(result "stored-warehouse-tax" '[:find ?tax :where [?e :warehouse/id 1] [?e :warehouse/tax ?tax]] [])]})

(defn search-control []
  (let [path (str (io/file stage "jvm-search"))]
    (let [kv (d/open-kv path)]
      (try (let [w (d/search-index-writer kv)]
             (d/write w "doc-a" "amber compass")
             (d/write w "doc-b" "violet needle")
             (d/commit w))
           (finally (d/close-kv kv))))
    (let [kv (d/open-kv path)]
      (try (let [hits (vec (d/search (d/new-search-engine kv) "compass"))]
             (assert (= ["doc-a"] hits))
             (spit (io/file stage "search.edn") (pr-str {:jvm-search hits})))
           (finally (d/close-kv kv))))))
(defn oracle [{:keys [id schema facts cases] :as group}]
  (let [path (str (io/file stage (str "jvm-" id)))]
    (with-open [c (d/get-conn path schema)] (d/transact! c facts))
    (with-open [c (d/get-conn path)]
      (assoc group :cases
             (mapv (fn [{:keys [query arguments independent-count] :as item}]
                     (let [actual (normalize (apply d/q query (d/db c) arguments) query)]
                       (when independent-count (assert (= independent-count (count actual)) (:id item)))
                       (cond-> (assoc item :jvm actual :kind (kind query))
                         (:unordered-window item)
                         (assoc :members (set (apply d/q (vec (take-while #(not= :limit %) query))
                                                     (d/db c) arguments)))))) cases)))))
(search-control)
(let [dsbs [(dsb-case "dsb-nullable" #'dsb/min-projection-and-outer-joins)
             (dsb-case "dsb-dimension" #'dsb/dimension-joins-and-sql-keys)]
      graph (for [f [:tc :sg] s [:cyclic :acyclic]] (rule-group f s false))
      all (concat groups [(ycsb-group true) (ycsb-group false) tpch-q6 tpcc-warehouse] graph [(rule-group :join1 nil false)]
                  (for [f [:tc :sg :join1]] (rule-group f nil true)))]
  (spit (io/file stage "cases.edn") (pr-str (into (mapv oracle all) dsbs)))
  (println "JVM-ORACLE-PASSED" (+ (count dsbs) (count all))))
