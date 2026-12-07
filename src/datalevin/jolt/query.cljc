(ns datalevin.jolt.query
  "Positive Datalog patterns over an immutable entity and attribute/value snapshot."
  (:require [datalevin.jolt.expressions :as expr]
            [datalevin.jolt.query.rules :as rule-engine]
            [datalevin.jolt.query.branches :as branches]
            [datalevin.jolt.query.ordered-join :as ordered-join]
            [datalevin.jolt.query.posting-bridge :as bridge]
            [datalevin.jolt.query.bound-rules :as bound-rules]
            [datalevin.jolt.query.projection :as projected]
            [datalevin.jolt.query.reachability :as reach]
            [datalevin.jolt.inputs :as inputs]
            [datalevin.jolt.window :as window]
            [datalevin.jolt.aggregate :as agg]
            [datalevin.parser :as p]))

(defn- bucket-cardinality [buckets]
  (reduce-kv (fn [n _ bucket] (+ n (count bucket))) 0 buckets))

(defn index-entities [entities]
  (let [ave (reduce-kv (fn [index e attrs]
                         (reduce-kv (fn [index a vs]
                                      (reduce (fn [index v] (update-in index [a v] (fnil conj #{}) e))
                                              index vs))
                                    index attrs))
                       {} entities)]
    ;; Keep counts with the AVE snapshot so attribute-only estimates avoid scanning values.
    (with-meta ave
      {::attribute-counts (reduce-kv (fn [counts a values]
                                        (assoc counts a (bucket-cardinality values)))
                                      {} ave)})))

(defn index-change [ave {:keys [e a v added]}]
  (let [values (get ave a)
        es (get values v)]
    (if (= (boolean added) (contains? es e))
      ave
      (let [es (if added (conj (or es #{}) e) (disj es e))
            values (if (seq es) (assoc values v es) (dissoc values v))
            updated (if (seq values) (assoc ave a values) (dissoc ave a))]
        (if-let [counts (::attribute-counts (meta ave))]
          (let [n (+ (get counts a 0) (if added 1 -1))]
            (vary-meta updated assoc ::attribute-counts
                       (if (pos? n) (assoc counts a n) (dissoc counts a))))
          updated)))))

(defn facts [{:keys [entities ave]} e a v]
  (if (some? e)
    (for [[attr vs] (if a (when-let [vs (get-in entities [e a])] [[a vs]]) (get entities e))
          value (if (some? v) (when (contains? vs v) [v]) vs)]
      [e attr value])
    (for [[attr values] (if a (when-let [vs (get ave a)] [[a vs]]) ave)
          [value es] (if (some? v) (when-let [es (get values v)] [[v es]]) values)
          eid es]
      [eid attr value])))

(defn- unsupported [what x]
  (throw (ex-info (str "Unsupported Jolt query " what) {:form x})))

(defn- term [x]
  (cond
    (instance? datalevin.parser.Variable x) [:var (:symbol x)]
    (instance? datalevin.parser.Constant x) [:constant (:value x)]
    (instance? datalevin.parser.Placeholder x) [:any nil]
    :else (unsupported "term" x)))

(defn- pattern [clause]
  (when-not (and (instance? datalevin.parser.Pattern clause)
                 (instance? datalevin.parser.DefaultSrc (:source clause))
                 (<= 1 (count (:pattern clause)) 3))
    (unsupported "clause" clause))
  (into (mapv term (:pattern clause)) (repeat (- 3 (count (:pattern clause))) [:any nil])))

(def ^:dynamic *document-query* nil)
(def ^:dynamic *ranked-query* nil)

(defn- compile-source-call [clause]
  (let [op (:symbol (:fn clause))
        [source attr spec options] (:args clause)
        binding (:binding clause)
        tuple (:binding binding)
        bindings (:bindings tuple)]
    (when-not (and (<= 3 (count (:args clause)) 4)
                   (instance? datalevin.parser.SrcVar source) (= '$ (:symbol source))
                   (instance? datalevin.parser.BindColl binding)
                   (instance? datalevin.parser.BindTuple tuple)
                   (if (= 'idoc-match op)
                     (= 3 (count bindings))
                     (#{3 4} (count bindings))))
      (unsupported "relational source or binding" clause))
    (let [inputs (mapv term (cond-> [attr spec] options (conj options)))
          outputs (mapv (fn [target]
                          (cond
                            (instance? datalevin.parser.BindIgnore target) [:any nil]
                            (instance? datalevin.parser.BindScalar target) (term (:variable target))
                            :else (unsupported "relational source binding" target)))
                        bindings)]
      {:kind :expression
       :vars (into #{} (keep (fn [[kind value]] (when (= kind :var) value))) inputs)
       :relation {:op op :inputs inputs :outputs outputs}
       :bindings (into #{} (keep (fn [[kind value]] (when (= kind :var) value))) outputs)})))

(defn- compile-clause [clause]
  (cond
    (branches/logical? clause) (branches/compile-branch clause)

    (instance? datalevin.parser.Pattern clause)
    {:kind :pattern :terms (pattern clause)}

    (instance? datalevin.parser.RuleExpr clause)
    (do
      (when-not (instance? datalevin.parser.DefaultSrc (:source clause))
        (unsupported "rule source" clause))
      {:kind :rule :name (:symbol (:name clause))
       :terms (mapv term (:args clause))})

    (instance? datalevin.parser.Predicate clause)
    (assoc (expr/compile-call (:fn clause) (:args clause)) :kind :expression)

    (instance? datalevin.parser.Function clause)
    (if (#{'idoc-match 'fulltext 'vec-neighbors} (:symbol (:fn clause)))
      (compile-source-call clause)
      (let [binding (:binding clause)
            call (expr/compile-call (:fn clause) (:args clause))]
        (if (instance? datalevin.parser.BindScalar binding)
          (assoc call :kind :expression :binding (:symbol (:variable binding)))
          (assoc call :kind :expression :output binding :bindings (inputs/bindings binding)))))

    :else (unsupported "clause" clause)))

(defn- value-of [row [kind x]]
  (case kind :constant x :var (get row x) nil))

(defn- match-row [row terms fact]
  (reduce (fn [bindings [[kind x] value]]
            (case kind
              :any bindings
              :constant (if (= x value) bindings (reduced nil))
              :var (if (contains? bindings x)
                     (if (= value (get bindings x)) bindings (reduced nil))
                     (assoc bindings x value))))
          row (map vector terms fact)))

;; Count index candidates before applying repeated-variable and constant checks.
(defn candidate-count [{:keys [entities ave]} [e a v]]
  (cond
    (some? e)
    (let [attrs (get entities e)]
      (if a
        (let [vs (get attrs a)]
          (if (some? v) (if (contains? vs v) 1 0) (count vs)))
        (if (some? v)
          (reduce-kv (fn [n _ vs] (if (contains? vs v) (inc n) n)) 0 attrs)
          (bucket-cardinality attrs))))

    a
    (if (some? v)
      (count (get-in ave [a v]))
      (if-let [counts (::attribute-counts (meta ave))]
        (get counts a 0)
        (bucket-cardinality (get ave a))))

    (some? v)
    (reduce-kv (fn [n _ values] (+ n (count (get values v)))) 0 ave)

    :else
    (if-let [counts (::attribute-counts (meta ave))]
      (reduce + 0 (vals counts))
      (reduce-kv (fn [n _ values] (+ n (bucket-cardinality values))) 0 ave))))

(defn- lookup-for [row terms]
  (mapv #(value-of row %) terms))

(defn- index-tuples [tuples arity]
  (reduce (fn [index tuple]
            (reduce (fn [index position]
                      (update-in index [:positions position (nth tuple position)]
                                 (fnil conj #{}) tuple))
                    index (range arity)))
          {:positions (vec (repeat arity {}))}
          tuples))

(defn- indexed-rule-candidates [row clause]
  (let [terms (:terms clause)
        index (:tuple-index clause)
        constraints (keep-indexed (fn [position term]
                                    (let [value (value-of row term)]
                                      (when (some? value) [position value])))
                                  terms)
        candidates (reduce (fn [best [position value]]
                             (let [posting (get-in index [:positions position value] #{})]
                               (if (or (nil? best) (< (count posting) (count best)))
                                 posting best)))
                           nil constraints)]
    (or candidates (:tuples clause))))

(defn- pattern-estimate [estimate row clause]
  (let [terms (:terms clause)
        lookup (lookup-for row terms)]
    (case (:kind clause)
      :pattern (estimate (into lookup (repeat (- 3 (count lookup)) nil)))
      :rule (count (filter #(match-row row terms %)
                           (indexed-rule-candidates row clause)))
      0)))

(defn- pattern-candidates [probe row clause]
  (let [terms (:terms clause)
        lookup (lookup-for row terms)]
    (case (:kind clause)
      :pattern (let [[e a v] (into lookup (repeat (- 3 (count lookup)) nil))]
                 (probe e a v))
      :rule (filter #(match-row row terms %) (indexed-rule-candidates row clause))
      [])))

(defn- choose-pattern [estimate row patterns]
  (if (and (empty? row) (= :rule (:kind (first patterns))))
    ;; A query that starts with a binary rule call often supplies the useful
    ;; join anchor (for example, an edge relation before two same-key lookups).
    ;; Choosing a slightly smaller but weakly selective lookup relation can
    ;; create a large cross product before this anchor is reached.
    [0 (first patterns)]
    (if (= 1 (count patterns))
    [0 (first patterns)]
    (reduce-kv (fn [[_ _ best-count :as best] i terms]
                 (let [n (pattern-estimate estimate row terms)]
                   (cond
                     (zero? n) (reduced nil)
                     (or (nil? best-count) (< n best-count)) [i terms n]
                     :else best)))
               nil patterns)))
    )

(defn- check-expression-vars [available expressions]
  (loop [available available remaining expressions]
    (when (seq remaining)
      (let [ready (filterv #(every? available (:vars %)) remaining)]
        (when (empty? ready)
          (unsupported "unbound predicate variable"
                       (vec (remove available (into #{} (mapcat :vars) remaining)))))
        (recur (into (into available (keep :binding) ready) (mapcat :bindings) ready)
               (filterv #(not (every? available (:vars %))) remaining))))))

(defn- expression-row [probe row {:keys [run binding]}]
  (let [value (run row probe)]
    (if binding
      (when (some? value)
        (if (contains? row binding)
          (when (= value (get row binding)) row)
          (assoc row binding value)))
      (when value row))))

(def ^:dynamic *nested-evaluator* nil)

(defn- expression-rows [probe row clause]
  (cond
    (:reach clause) (keep #(match-row row (:terms clause) %) ((:reach clause) probe row))
    (or (:logical clause) (:bound-rule clause)) (*nested-evaluator* clause row)
    (:output clause) (when-some [value ((:run clause) row probe)]
                       (inputs/expand row (:output clause) value))
    :else (if-let [{:keys [op inputs outputs]} (:relation clause)]
    (let [[attr spec options] (mapv #(value-of row %) inputs)
          document-value? (not= :any (first (nth outputs 2)))
          tuples (if (= 'idoc-match op)
                   (if *document-query*
                     (*document-query* attr spec options document-value?)
                     (unsupported "idoc-match source" attr))
                   (if *ranked-query*
                     (*ranked-query* op attr spec options document-value? false)
                     (unsupported "ranked source" attr)))]
      (keep #(match-row row outputs %) tuples))
    (when-let [bound (expression-row probe row clause)] [bound]))))

(defn- direct-document-results [parsed rows patterns expressions columns]
  (let [{:keys [op inputs outputs]} (:relation (first expressions))]
    (when (and (= 'idoc-match op) *document-query* (= 1 (count rows))
               (empty? patterns) (= 1 (count expressions)) (empty? (:qwith parsed))
               ;; The bounded access path can stop the scan early.
               (nil? (:qlimit parsed)))
      (let [row (first rows)
            bindings (into {} (keep-indexed (fn [i [kind variable]]
                                              (when (= :var kind) [variable i])))
                           outputs)
            indexes (mapv bindings columns)]
        ;; Repeated bindings and variables already present in the input row
        ;; require equality checks by the normal relational source evaluator.
        (when (and (= (count bindings) (count (filter #(= :var (first %)) outputs)))
                   (not-any? #(contains? row %) (keys bindings))
                   (every? some? indexes))
          (let [[attr spec options] (mapv #(value-of row %) inputs)
                tuples (*document-query* attr spec options (not= :any (first (nth outputs 2))))]
            (into #{} (map (fn [tuple] (mapv tuple indexes))) tuples)))))))

(def ^:dynamic *posting-join* nil)
(def ^:dynamic *finite-posting-join* nil)
(def ^:dynamic *posting-bridge* nil)
(def ^:dynamic *bridge-plans* nil)

(defn- posting-anchor [row clause]
  (let [[[kind entity] attr value] (:terms clause)
        a (value-of row attr)
        v (value-of row value)]
    (when (and (= :pattern (:kind clause)) (= kind :var)
               (not (contains? row entity)) (keyword? a) (some? v))
      [entity a v])))

(defn- pair-candidates [row [entity a v] remaining]
  (some (fn [[index other]]
          (let [[target attr value] (:terms other)
                b (value-of row attr)
                w (value-of row value)]
            (when (and (= :pattern (:kind other)) (= target [:var entity]) (keyword? b) (some? w))
              (when-some [ids (*posting-join* a v b w)]
                [index ids]))))
        (map-indexed vector remaining)))

(defn- finite-pair-candidates [row [entity a v] remaining expressions]
  (some (fn [{:keys [vars finite-domain]}]
          (when-some [{:keys [variable values]} finite-domain]
            (when (and (not (contains? row variable))
                       (every? #(contains? row %) (disj vars variable)))
              (let [alternatives (into #{} (map #(value-of row %)) values)]
                (when-not (contains? alternatives nil)
                  (some (fn [{:keys [kind terms]}]
                          (let [[target attr value] terms
                                b (value-of row attr)]
                            (when (and (= kind :pattern) (= target [:var entity]) (keyword? b)
                                       (not= a b) (= value [:var variable]))
                              (*finite-posting-join* a v b alternatives))))
                        remaining))))))
        expressions))

(defn- defer-reach? [row clause patterns]
  (and (:reach clause)
       (some (fn [[kind x]] (and (= kind :var) (not (contains? row x)))) (:terms clause))
       (some (fn [pattern]
               (when (= :pattern (:kind pattern))
                 (let [[e a v] (lookup-for row (:terms pattern))]
                   (or (some? e) (and (some? a) (some? v)))))) patterns)))

(defn- join-results [probe estimate accumulate result row patterns expressions]
  (if-let [[i clause] (first (keep-indexed (fn [i clause]
                                            (when (and (every? #(contains? row %) (:vars clause))
                                                       (not (defer-reach? row clause patterns))
                                                       (not (bound-rules/defer-scoring? clause row patterns)))
                                              [i clause]))
                                          expressions))]
    (let [remaining (into (subvec expressions 0 i) (subvec expressions (inc i)))]
      (reduce (fn [result bindings]
                (join-results probe estimate accumulate result bindings patterns remaining))
              result (expression-rows probe row clause)))
    (if (empty? patterns)
      (accumulate result row)
      (if-let [[vars tuples pending] (and (seq *bridge-plans*)
                                          (bridge/candidates *bridge-plans* *posting-bridge* row patterns))]
        (reduce (fn [out tuple]
                  (join-results probe estimate accumulate out (into row (map vector vars tuple)) pending expressions))
                result tuples)
        (if-let [[i clause] (choose-pattern estimate row patterns)]
          (let [terms (:terms clause)
                remaining (into (subvec patterns 0 i) (subvec patterns (inc i)))
                [entity :as anchor] (when (or *posting-join* *finite-posting-join*) (posting-anchor row clause))
                pair (when (and anchor *posting-join*) (pair-candidates row anchor remaining))
                finite (when (and anchor *finite-posting-join* (nil? pair))
                         (finite-pair-candidates row anchor remaining expressions))]
            (cond
              pair (let [[index ids] pair
                         pending (into (subvec remaining 0 index) (subvec remaining (inc index)))]
                     (reduce (fn [out id]
                               (join-results probe estimate accumulate out (assoc row entity id) pending expressions))
                             result ids))
              :else (reduce (fn [result fact]
                              (if-let [bindings (match-row row terms fact)]
                                (join-results probe estimate accumulate result bindings remaining expressions)
                                result))
                            ;; Finite filtering leaves the anchor order and ordinary bindings intact.
                            result (or finite (pattern-candidates probe row clause)))))
          result)))))

(defn- minimum [initialized? current candidate]
  ;; Aggregate MIN uses Clojure compare, unlike ordered query predicates.
  (if (or (not initialized?) (neg? (compare candidate current))) candidate current))

(defn- sql-minimum [_ current candidate]
  (if (= candidate :datalevin-bench.core/sql-null)
    current
    (if (or (nil? current) (neg? (compare candidate current))) candidate current)))

(def ^:private aggregate-steps
  {"min" minimum
   "datalevin-bench.core/sql-min" sql-minimum})

(defn- aggregate-column [element]
  (let [f (:fn element)
        step (when (instance? datalevin.parser.PlainSymbol f)
               (get aggregate-steps (str (:symbol f))))
        args (:args element)]
    (when-not (and step (= 1 (count args)) (instance? datalevin.parser.Variable (first args)))
      (unsupported "aggregate (expected a registered unary MIN)" element))
    [(:symbol (first args)) step]))

(defn- projection [find with-vars having inputs]
  (let [elements (p/find-elements find)]
    (cond
      (or (seq having) (some #(or (p/pull? %) (p/find-expr? %)) elements))
      [:grouped (projected/prepare elements with-vars having inputs)]
      ;; Ungrouped MIN is insensitive to tuple multiplicity; retain its
      ;; constant-memory path for existing immutable revision callers.
      (every? #(and (p/aggregate? %)
                    (contains? aggregate-steps (str (:symbol (:fn %))))) elements)
      [:minimum (mapv aggregate-column elements)]
      (or (seq with-vars) (some p/aggregate? elements))
      [:grouped (agg/prepare elements with-vars)]
      :else
      [:variables
       (mapv (fn [element]
               (when-not (instance? datalevin.parser.Variable element)
                 (unsupported "projection" element))
               (:symbol element))
             elements)])))

(defn- accumulate-minima [columns minima row]
  (if (nil? minima)
    (mapv (fn [[variable step]] (step false nil (get row variable))) columns)
    (reduce-kv (fn [out i [variable step]]
                 (let [current (nth out i)
                       value (step true current (get row variable))]
                   (if (identical? current value) out (assoc out i value))))
               minima columns)))

(def ^:dynamic *unindexed-attrs* #{})

(defn check-value-search [a]
  (when (contains? *unindexed-attrs* a)
    (throw (ex-info (str "Attribute " a " has :db/noindex true; bind the entity before reading it")
                    {:attribute a}))))

(defrecord PreparedQuery [parsed clauses])

(defn prepare [query]
  (let [qm (if (map? query) query (p/query->map query))]
    (when-not (every? #{:find :in :where :with :order-by :limit :offset :having} (keys qm))
      (unsupported "section" (keys qm)))
    (let [parsed (p/parse-query qm)]
      (->PreparedQuery parsed (mapv compile-clause (:qwhere parsed))))))

(def ^:dynamic *access-methods* #{:ave :idoc :fulltext :vector})
(def ^:dynamic *access-source* nil)
(def ^:dynamic *access-observer* nil)
(def ^:dynamic *entity-access* nil)

(defn- rank-bound [parsed row rank direct reversed]
  (some (fn [clause]
          (when (and (instance? datalevin.parser.Predicate clause)
                     (= 2 (count (:args clause))))
            (let [op (get-in clause [:fn :symbol])
                  [left right] (:args clause)
                  [term bound] (cond (direct op) [left right] (reversed op) [right left])]
              (when (and (instance? datalevin.parser.Variable term) (= rank (:symbol term)))
                (cond
                  (instance? datalevin.parser.Constant bound) (:value bound)
                  (instance? datalevin.parser.Variable bound) (get row (:symbol bound)))))))
        (:qwhere parsed)))

(defn- choose-access [{:keys [parsed clauses]} rows]
  (let [{:keys [qfind qlimit qoffset qorder qwith]} parsed
        primary (first qorder)
        order-key (if (integer? primary) (:symbol (nth (p/find-elements qfind) primary nil)) primary)
        direction (second qorder)
        row (first rows)
        logical? (some :logical clauses)
        lower (when order-key (rank-bound parsed row order-key #{'>= '>} #{'<= '<}))
        upper (when order-key (rank-bound parsed row order-key #{'<= '<} #{'>= '>}))
        qlimit (if (symbol? qlimit) (get row qlimit) qlimit)
        qoffset (if (symbol? qoffset) (get row qoffset) qoffset)]
    (when (and (= 1 (count rows)) (instance? datalevin.parser.FindRel qfind)
               (empty? qwith) (not-any? p/aggregate? (p/find-elements qfind))
               (pos-int? qlimit) (or (nil? qoffset) (= 0 qoffset))
               (not-any? #(= :rule (:kind %)) clauses)
               (<= (count (filter :relation clauses)) 1))
      (let [alternatives
            (keep-indexed
              (fn [index {:keys [kind terms relation vars]}]
                (let [[entity attribute value] terms
                      [e a] (mapv #(value-of row %) [entity attribute])
                      op (:op relation)
                      outputs (:outputs relation)
                      primary-output (nth outputs 3 nil)
                      method (case op idoc-match :idoc fulltext :fulltext
                                   vec-neighbors :vector nil)
                      base {:clause-index index :limit qlimit}]
                  (cond
                    (and (not logical?) method (contains? *access-methods* method)
                         (every? #(contains? row %) vars)
                         (if (= method :idoc)
                           (nil? primary)
                           (and (= [:var order-key] primary-output)
                                (= direction (if (= method :vector) :asc :desc)))))
                    (assoc base :method method :mode (if order-key :adaptive-top-k :adaptive-limit)
                           :op op :inputs (mapv #(value-of row %) (:inputs relation))
                           :terms outputs :primary-index (when order-key 3)
                           :order-key order-key :direction direction)

                    (and (contains? *access-methods* :ave) (= kind :pattern)
                         (nil? e) (keyword? a)
                         (or (and (nil? primary) (= :constant (first value))
                                  (not-any? :relation clauses))
                             (and (= [:var order-key] value) (#{:asc :desc} direction)
                                  (not (contains? row order-key)))))
                    (let [graph (when (and order-key (or (some? lower) (some? upper))
                                           (not-any? :relation clauses))
                                  (ordered-join/plan clauses row index))]
                      (when (or graph (not logical?))
                        (cond-> (assoc base :method :ave :mode (if order-key :adaptive-top-k :adaptive-limit)
                                            :attribute a :terms terms
                                            :primary-index (when order-key 2)
                                            :direction direction :order-key order-key
                                            :lower lower :value (if order-key upper (second value)))
                          graph (assoc :graph-join (assoc graph :plain-access? (not logical?)))))))))
              clauses)]
        (or (some #(when (not= :ave (:method %)) %) alternatives)
            (first alternatives))))))

(defn access-plan [query args]
  (let [compiled (if (instance? PreparedQuery query) query (prepare query))]
    (choose-access compiled (:rows (inputs/prepare (get-in compiled [:parsed :qin]) args)))))

(defn access-alternatives [plan]
  (when plan
    (cond-> [plan]
      (get-in plan [:graph-join :plain-access?]) (conj (dissoc plan :graph-join)))))

(defn- entity-projection [plan row patterns expressions]
  (when (and *entity-access* (= :ave (:method plan)) (seq patterns))
    (let [{:keys [read-entity schema]} *entity-access*
          [entity :as driving] (:terms plan)
          bound (into (set (keys row)) (keep (fn [[kind x]] (when (= kind :var) x))) driving)
          ;; A cardinality-one field with a fresh variable cannot multiply a row.
          fields (mapv (fn [{[e [ak a] [vk v]] :terms}]
                         (when (and (= entity e) (= ak :constant) (keyword? a)
                                    (contains? schema a)
                                    (not= :db.cardinality/many (get-in schema [a :db/cardinality]))
                                    (= vk :var) (not (contains? bound v)))
                           [a v]))
                       patterns)]
      (when (and (= :var (first entity)) (every? some? fields)
                 (= (count fields) (count (into #{} (map second) fields)))
                 (every? #(and (:run %) (not (:binding %)) (not (:output %))
                               (every? bound (:vars %))) expressions))
        (fn [bindings probe]
          (when (every? #((:run %) bindings probe) expressions)
            (let [attrs (read-entity (get bindings (second entity)))]
              (reduce (fn [bindings [a v]]
                        (if-some [value (first (get attrs a))]
                          (assoc bindings v value)
                          (reduced nil)))
                      bindings fields))))))))

(def ^:private ordered-join-budget 4096)
(def ^:private ordered-join-work-budget 65536)

(defn- ordered-domain [clauses row variable probe estimate abandon]
  (let [patterns (filterv #(= :pattern (:kind %)) clauses)
        expressions (filterv #(= :expression (:kind %)) clauses)]
    (first
      (join-results probe estimate
                    (fn [[out n] bindings]
                      (when (= n ordered-join-budget) (throw abandon))
                      [(update out (bindings variable) (fnil conj []) bindings) (inc n)])
                    [{} 0] row patterns expressions))))

(defn- complete-order-ties? [rows comparator]
  (some (fn [[left right]] (zero? (comparator left right)))
        (partition 2 1 (sort comparator rows))))

(defn- adaptive-results [plan row clauses probe estimate columns comparator nested bridges]
  (let [{:keys [clause-index terms primary-index limit order-key direction graph-join]} plan
        {:keys [connector-index domain-indexes variable]} graph-join
        abandon (when graph-join (ex-info "Adaptive ordered join budget" {}))
        work (volatile! 0)
        spend (fn [] (when (> (vswap! work inc) ordered-join-work-budget) (throw abandon)))
        probe (if graph-join
                (let [source probe]
                  (fn [e a v]
                    (spend)
                    (eduction (map (fn [fact] (spend) fact)) (source e a v))))
                probe)
        remaining (into [] (keep-indexed (fn [i clause]
                                           (when-not (or (= i clause-index) (= i connector-index)
                                                         (contains? domain-indexes i))
                                             clause))) clauses)
        patterns (filterv #(= :pattern (:kind %)) remaining)
        expressions (filterv #(= :expression (:kind %)) remaining)
        connector (when graph-join (nth clauses connector-index))
        domain (when graph-join
                 (delay
                   (ordered-domain (into [] (keep-indexed (fn [i clause]
                                                           (when (contains? domain-indexes i) clause)))
                                         clauses)
                                   row variable probe estimate abandon)))
        project-entity (when-not graph-join (entity-projection plan row patterns expressions))
        add (fn [out bindings]
              (when graph-join (spend))
              (conj out (mapv bindings columns)))
        collect (fn [out bindings]
                  (join-results probe estimate add out bindings patterns expressions))
        collect-graph (fn [out bound]
                        (reduce (fn [out fact]
                                  (if-some [bindings (match-row bound (:terms connector) fact)]
                                    (reduce (fn [out member] (collect out (merge member bindings)))
                                            out (get @domain (bindings variable)))
                                    out))
                                out (pattern-candidates probe bound connector)))
        result (volatile! #{})
        visited (volatile! 0)
        column (when order-key (.indexOf columns order-key))
        better? (if (= direction :asc)
                  #(neg? (compare %1 %2)) #(pos? (compare %1 %2)))
        cutoff (fn []
                 (when (and column (<= limit (count @result)))
                   (nth (sort (if (= direction :asc) compare #(compare %2 %1))
                              (map #(nth % column) @result))
                        (dec limit))))
        consume (fn consume
                  ([tuple] (consume tuple (when primary-index (nth tuple primary-index))))
                  ([tuple frontier]
                   (let [boundary (when (some? frontier) (cutoff))]
                     (cond
                       (and (some? boundary) (better? boundary frontier)) false
                       (and graph-join (= ordered-join-budget @visited)) (throw abandon)
                       (and graph-join (empty? @domain)) false
                       :else
                       (do
                         (vswap! visited inc)
                         (when-let [bound (match-row row terms tuple)]
                           (cond
                             graph-join (vswap! result collect-graph bound)
                             project-entity (when-let [projected (project-entity bound probe)]
                                              (vswap! result add projected))
                             :else (vswap! result collect bound)))
                         (or primary-index (< (count @result) limit)))))))]
    (try
      (binding [*nested-evaluator* (partial nested probe)
                *posting-join* (when-not graph-join *posting-join*)
                *finite-posting-join* (when-not graph-join *finite-posting-join*)
                *posting-bridge* (when-not graph-join *posting-bridge*)
                *bridge-plans* (when-not graph-join bridges)]
        (when (*access-source* plan consume)
          ;; If every explicit sort key ties, the ordinary executor determines row order.
          (when-not (and graph-join (complete-order-ties? @result comparator))
            (when *access-observer*
              (*access-observer* (cond-> (assoc plan :visited @visited)
                                   (and domain (realized? domain)) (assoc :domain-size (count @domain)))))
            @result)))
      (catch clojure.lang.ExceptionInfo e
        (when-not (identical? abandon e) (throw e))))))

(defn- existence-result [collect]
  ;; A nested negation needs only the first complete witness across all joins.
  (let [witness (ex-info "Existence witness" {})]
    (try
      (collect (fn [_ _] (throw witness)) nil)
      []
      (catch clojure.lang.ExceptionInfo e
        (if (identical? witness e) [[]] (throw e))))))

(defn- bounded-members [collect columns]
  (let [full (ex-info "Antijoin membership budget" {})]
    (try
      (collect (fn [out row]
                 (let [members (conj out (mapv row columns))]
                   (when (> (count members) 4096) (throw full))
                   members)) #{})
      (catch clojure.lang.ExceptionInfo e
        (if (identical? full e) :too-many (throw e))))))

(defn- scope-clauses [clauses variables]
  (second
    (reduce (fn [[bound out] clause]
              (if (= :expression (:kind clause))
                (let [clause (branches/scope clause bound)]
                  [(into bound (cond-> (:bindings clause #{})
                                 (:binding clause) (conj (:binding clause))))
                   (conj out clause)])
                [(into bound (keep (fn [[kind x]] (when (= :var kind) x))) (:terms clause))
                 (conj out clause)]))
            [variables []] clauses)))

(defn execute-with [query args probe estimate]
  (let [restricted *unindexed-attrs*
        estimate (if (empty? restricted) estimate
                   (fn [[e a _ :as lookup]]
                     (if (and (nil? e) (contains? restricted a)) Long/MAX_VALUE (estimate lookup))))
        probe (if (empty? restricted) probe
                (fn [e a v]
                  (when (nil? e) (check-value-search a))
                  (probe e a v)))
        {:keys [parsed clauses] :as compiled} (if (instance? PreparedQuery query) query (prepare query))]
    (let [{:keys [qfind qin]} parsed
          {:keys [rows scalars variables rules]} (inputs/prepare qin args)
          clauses (-> clauses (reach/specialize variables rules) (bound-rules/specialize variables rules))
          compiled-rule-calls (filterv #(= :rule (:kind %)) clauses)
          goal-rows (if (seq compiled-rule-calls)
                      (into (vec rows)
                            (mapcat (fn [row]
                                      (mapcat (fn [clause]
                                                (let [terms (:terms clause)
                                                      [e a v] (lookup-for row terms)]
                                                  (when (and (= :pattern (:kind clause))
                                                             (or (some? e) (some? v)))
                                                    (keep #(match-row row terms %) (probe e a v)))))
                                              (filter #(= :pattern (:kind %)) clauses)))
                                    rows))
                      rows)
          rule-goals (vec (for [{:keys [name terms]} compiled-rule-calls
                                row goal-rows]
                            {:name name
                             :constraints (reduce-kv (fn [constraints i [kind x]]
                                                       (case kind
                                                         :constant (assoc constraints i x)
                                                         :var (if (contains? row x)
                                                                (assoc constraints i (get row x))
                                                                constraints)
                                                         constraints))
                                                     {} terms)}))
          rule-relations (when (seq compiled-rule-calls)
                           (when-not rules
                             (unsupported "rules input (expected % and a rule program)" query))
                           (rule-engine/evaluate rules probe
                                                 (into #{} (map :name) compiled-rule-calls)
                                                 rule-goals))
          [kind columns] (projection qfind (mapv :symbol (:qwith parsed)) (:qhaving parsed) scalars)
          clauses (scope-clauses clauses variables)
          direct-terms (:terms (first clauses))
          direct-rule-results? (and (= kind :variables)
                                    (instance? datalevin.parser.FindRel qfind)
                                    (= [{}] rows)
                                    (= 1 (count clauses))
                                    (= :rule (:kind (first clauses)))
                                    (= direct-terms (mapv (fn [v] [:var v]) columns))
                                    (= (count columns) (count (set columns)))
                                    (empty? (:qwith parsed))
                                    (not-any? #(contains? parsed %) [:order-by :limit :offset]))
          patterns (mapv (fn [clause]
                           (if (= :rule (:kind clause))
                             (let [tuples (rule-engine/rule-tuples rule-relations (:name clause))]
                               (cond-> (assoc clause :tuples tuples)
                                 (not direct-rule-results?)
                                 (assoc :tuple-index (index-tuples tuples (count (:terms clause))))))
                             clause))
                         (filter #(contains? #{:pattern :rule} (:kind %)) clauses))
          select-window (window/prepare parsed scalars)
          pattern-vars (into #{} (mapcat (fn [clause]
                                           (keep (fn [[kind x]] (when (= kind :var) x))
                                                 (:terms clause)))
                                         patterns))
          available (into pattern-vars variables)
          expressions (filterv #(= :expression (:kind %)) clauses)
          _ (check-expression-vars available expressions)
          branch-results (volatile! {})
          anti-cache (volatile! {})
          nested (fn [active-probe clause row]
                   (let [execute (fn [q params] (execute-with q params active-probe estimate))]
                     (if (:bound-rule clause)
                       (bound-rules/rows clause row prepare execute match-row active-probe restricted)
                       (or (bound-rules/score-rows clause row active-probe restricted scalars)
                           (branches/rows clause row scalars rules prepare execute branch-results anti-cache)))))
          bridges (when *posting-bridge* (bridge/plans patterns))
          collect (fn [accumulate initial]
                    (binding [*nested-evaluator* (partial nested probe) *bridge-plans* bridges]
                      (reduce (fn [out row]
                              (join-results probe estimate accumulate out row patterns expressions))
                            initial rows)))
          result (case kind
                   :grouped
                   (let [unwindowed-order? (and (:qorder parsed)
                                                (or (nil? (:qlimit parsed)) (= -1 (:qlimit parsed)))
                                                (or (nil? (:qoffset parsed)) (= 0 (:qoffset parsed))))
                         finish (or (when unwindowed-order? (:finish-ordered columns)) (:finish columns))]
                     (finish (collect (:collect columns) #{})))
                   :minimum (if-let [minima (collect (partial accumulate-minima columns) nil)]
                     (list minima)
                     ())
                   (cond
                     (:bounded-members? compiled) (bounded-members collect columns)
                     (:existence-only? compiled) (existence-result collect)
                     direct-rule-results? (:tuples (first patterns))
                     :else (or (when *access-source*
                                 (let [comparator (window/order-comparator parsed)]
                                   (some #(adaptive-results % (first rows) clauses probe estimate columns
                                                            comparator nested bridges)
                                         (access-alternatives (choose-access compiled rows)))))
                               (direct-document-results parsed rows patterns expressions columns)
                               (collect (fn [out row] (conj out (mapv row columns))) #{}))))]
      (cond
        (instance? datalevin.parser.FindRel qfind) (if select-window (select-window result) result)
        (instance? datalevin.parser.FindTuple qfind) (first result)
        (instance? datalevin.parser.FindScalar qfind) (ffirst result)
        (instance? datalevin.parser.FindColl qfind) (mapv first (if select-window (select-window result) result))
        :else (unsupported "find shape" qfind)))))

(defn execute [query db args]
  (execute-with query args (partial facts db) (partial candidate-count db)))
