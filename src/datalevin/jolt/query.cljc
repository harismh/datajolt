(ns datalevin.jolt.query
  "Positive Datalog patterns over an immutable entity and attribute/value snapshot."
  (:require [datalevin.jolt.expressions :as expr]
            [datalevin.jolt.query.rules :as rule-engine]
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

(defn- compile-document-call [clause]
  (let [[source attr spec options] (:args clause)
        binding (:binding clause)
        tuple (:binding binding)
        bindings (:bindings tuple)]
    (when-not (and (<= 3 (count (:args clause)) 4)
                   (instance? datalevin.parser.SrcVar source) (= '$ (:symbol source))
                   (instance? datalevin.parser.BindColl binding)
                   (instance? datalevin.parser.BindTuple tuple)
                   (= 3 (count bindings)))
      (unsupported "idoc-match source or binding" clause))
    (let [inputs (mapv term (cond-> [attr spec] options (conj options)))
          outputs (mapv (fn [target]
                          (cond
                            (instance? datalevin.parser.BindIgnore target) [:any nil]
                            (instance? datalevin.parser.BindScalar target) (term (:variable target))
                            :else (unsupported "idoc-match binding" target)))
                        bindings)]
      {:kind :expression
       :vars (into #{} (keep (fn [[kind value]] (when (= kind :var) value))) inputs)
       :relation {:inputs inputs :outputs outputs}
       :bindings (into #{} (keep (fn [[kind value]] (when (= kind :var) value))) outputs)})))

(defn- compile-clause [clause]
  (cond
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
    (if (= 'idoc-match (:symbol (:fn clause)))
      (compile-document-call clause)
      (let [binding (:binding clause)]
        (when-not (and (instance? datalevin.parser.BindScalar binding)
                       (instance? datalevin.parser.Variable (:variable binding)))
          (unsupported "function binding (expected a scalar variable)" binding))
        (assoc (expr/compile-call (:fn clause) (:args clause))
               :kind :expression :binding (:symbol (:variable binding)))))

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

(defn- pattern-estimate [estimate row clause]
  (let [terms (:terms clause)
        lookup (lookup-for row terms)]
    (case (:kind clause)
      :pattern (estimate (into lookup (repeat (- 3 (count lookup)) nil)))
      :rule (count (filter #(match-row row terms %) (:tuples clause)))
      0)))

(defn- pattern-candidates [probe row clause]
  (let [terms (:terms clause)
        lookup (lookup-for row terms)]
    (case (:kind clause)
      :pattern (let [[e a v] (into lookup (repeat (- 3 (count lookup)) nil))]
                 (probe e a v))
      :rule (:tuples clause)
      [])))

(defn- choose-pattern [estimate row patterns]
  (if (= 1 (count patterns))
    [0 (first patterns)]
    (reduce-kv (fn [[_ _ best-count :as best] i terms]
                 (let [n (pattern-estimate estimate row terms)]
                   (cond
                     (zero? n) (reduced nil)
                     (or (nil? best-count) (< n best-count)) [i terms n]
                     :else best)))
               nil patterns)))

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

(defn- expression-rows [probe row clause]
  (if-let [{:keys [inputs outputs]} (:relation clause)]
    (let [[attr spec options] (mapv #(value-of row %) inputs)]
      (when-not *document-query* (unsupported "idoc-match source" attr))
      (keep #(match-row row outputs %)
            (*document-query* attr spec options (not= :any (first (nth outputs 2))))))
    (when-let [bound (expression-row probe row clause)] [bound])))

(defn- join-results [probe estimate accumulate result row patterns expressions]
  (if-let [[i clause] (first (keep-indexed (fn [i clause]
                                            (when (every? #(contains? row %) (:vars clause))
                                              [i clause]))
                                          expressions))]
    (let [remaining (into (subvec expressions 0 i) (subvec expressions (inc i)))]
      (reduce (fn [result bindings]
                (join-results probe estimate accumulate result bindings patterns remaining))
              result (expression-rows probe row clause)))
    (if (empty? patterns)
      (accumulate result row)
      (if-let [[i clause] (choose-pattern estimate row patterns)]
        (let [terms (:terms clause)
              remaining (into (subvec patterns 0 i) (subvec patterns (inc i)))]
          (reduce (fn [result fact]
                    (if-let [bindings (match-row row terms fact)]
                      (join-results probe estimate accumulate result bindings remaining expressions)
                      result))
                  result (pattern-candidates probe row clause)))
        result))))

(defn- inputs [qin args]
  (let [db-input (first qin)
        rest-inputs (subvec (vec qin) 1)
        rules? (and (seq rest-inputs)
                    (instance? datalevin.parser.BindScalar (first rest-inputs))
                    (instance? datalevin.parser.RulesVar
                               (:variable (first rest-inputs))))
        scalar-inputs (if rules? (subvec rest-inputs 1) rest-inputs)
        variables (mapv (fn [input]
                          (when-not (and (instance? datalevin.parser.BindScalar input)
                                         (instance? datalevin.parser.Variable (:variable input)))
                            (unsupported "input binding" input))
                          (:symbol (:variable input))) scalar-inputs)
        scalar-args (if rules?
                      (if (seq args) (subvec (vec args) 1) [])
                      (vec args))]
    (when-not (and (instance? datalevin.parser.BindScalar db-input)
                   (instance? datalevin.parser.SrcVar (:variable db-input))
                   (= '$ (:symbol (:variable db-input)))
                   (= (count variables) (count scalar-args))
                   (= (count args) (+ (count scalar-args) (if rules? 1 0))))
      (unsupported "inputs (expected $ followed by optional %, then scalar arguments)"
                   (mapv p/source qin)))
    {:values (zipmap variables scalar-args)
     :rules (when rules? (first args))}))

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

(defn- projection [find with-vars]
  (let [elements (p/find-elements find)]
    (cond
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
    (when-not (every? #{:find :in :where :with :order-by :limit :offset} (keys qm))
      (unsupported "section" (keys qm)))
    (let [parsed (p/parse-query qm)]
      (->PreparedQuery parsed (mapv compile-clause (:qwhere parsed))))))

(defn execute-with [query args probe estimate]
  (let [restricted *unindexed-attrs*
        estimate (if (empty? restricted) estimate
                   (fn [[e a _ :as lookup]]
                     (if (and (nil? e) (contains? restricted a)) Long/MAX_VALUE (estimate lookup))))
        probe (if (empty? restricted) probe
                (fn [e a v]
                  (when (nil? e) (check-value-search a))
                  (probe e a v)))
        {:keys [parsed clauses]} (if (instance? PreparedQuery query) query (prepare query))]
    (let [{:keys [qfind qin]} parsed
          compiled-rule-calls (filterv #(= :rule (:kind %)) clauses)
          {:keys [values rules]} (inputs qin args)
          rule-relations (when (seq compiled-rule-calls)
                           (when-not rules
                             (unsupported "rules input (expected % and a rule program)" query))
                           (rule-engine/evaluate rules probe))
          patterns (mapv (fn [clause]
                           (if (= :rule (:kind clause))
                             (assoc clause :tuples
                                    (rule-engine/rule-tuples rule-relations (:name clause)))
                             clause))
                         (filter #(contains? #{:pattern :rule} (:kind %)) clauses))
          expressions (filterv #(= :expression (:kind %)) clauses)
          initial values
          select-window (window/prepare parsed initial)
          pattern-vars (into #{} (mapcat (fn [clause]
                                           (keep (fn [[kind x]] (when (= kind :var) x))
                                                 (:terms clause)))
                                         patterns))
          _ (check-expression-vars (into pattern-vars (keys initial)) expressions)
          [kind columns] (projection qfind (mapv :symbol (:qwith parsed)))
          result (case kind
                   :grouped ((:finish columns) (join-results probe estimate (:collect columns) #{}
                                                            initial patterns expressions))
                   :minimum (if-let [minima (join-results probe estimate (partial accumulate-minima columns) nil
                                                initial patterns expressions)]
                     (list minima)
                     ())
                   (join-results probe estimate (fn [rows row] (conj rows (mapv row columns))) #{}
                                 initial patterns expressions))]
      (cond
        (instance? datalevin.parser.FindRel qfind) (if select-window (select-window result) result)
        (instance? datalevin.parser.FindTuple qfind) (first result)
        (instance? datalevin.parser.FindScalar qfind) (ffirst result)
        (instance? datalevin.parser.FindColl qfind) (mapv first (if select-window (select-window result) result))
        :else (unsupported "find shape" qfind)))))

(defn execute [query db args]
  (execute-with query args (partial facts db) (partial candidate-count db)))
