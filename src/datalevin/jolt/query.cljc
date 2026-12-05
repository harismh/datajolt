(ns datalevin.jolt.query
  "Positive Datalog patterns over an immutable entity and attribute/value snapshot."
  (:require [datalevin.parser :as p]))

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

(def ^:private comparison-ops #{"=" "not=" "<" "<=" ">" ">=" "==" "!="})

(defn- predicate [clause]
  (let [op (when (instance? datalevin.parser.PlainSymbol (:fn clause))
             (some-> (get-in clause [:fn :symbol]) str))
        args (:args clause)]
    (when-not (and (instance? datalevin.parser.Predicate clause)
                   (contains? comparison-ops op)
                   (= 2 (count args)))
      (unsupported "predicate" clause))
    {:kind :predicate
     :op op
     :args (mapv (fn [arg]
                   (cond
                     (instance? datalevin.parser.Variable arg) [:var (:symbol arg)]
                     (instance? datalevin.parser.Constant arg) [:constant (:value arg)]
                     :else (unsupported "predicate argument" arg))) args)}))

(defn- compile-clause [clause]
  (if (instance? datalevin.parser.Pattern clause)
    {:kind :pattern :terms (pattern clause)}
    (predicate clause)))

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

(defn- choose-pattern [estimate row patterns]
  (if (= 1 (count patterns))
    [0 (lookup-for row (first patterns))]
    (reduce-kv (fn [[_ _ best-count :as best] i terms]
                 (let [lookup (lookup-for row terms)
                       n (estimate lookup)]
                   (cond
                     (zero? n) (reduced nil)
                     (or (nil? best-count) (< n best-count)) [i lookup n]
                     :else best)))
               nil patterns)))

(defn- compare-ordered [x y]
  ;; Comparison follows Clojure ordering for same-type values and numeric
  ;; cross-types. Datalevin's full cross-type comparator is JVM-only.
  (when-not (or (= (type x) (type y))
                (and (number? x) (number? y)))
    (unsupported "comparison types (expected matching types or numbers)" [x y]))
  (compare x y))

(defn- compare-values [op x y]
  (case op
    "=" (= x y)
    "not=" (not= x y)
    "==" (clojure.core/== x y)
    "!=" (not= x y)
    "<" (neg? (compare-ordered x y))
    "<=" (not (pos? (compare-ordered x y)))
    ">" (pos? (compare-ordered x y))
    ">=" (not (neg? (compare-ordered x y)))))

(defn- ready-predicate? [row {:keys [args]}]
  (every? (fn [[kind x]] (or (= kind :constant) (contains? row x))) args))

(defn- run-predicate [row {:keys [op args]}]
  (let [values (mapv #(value-of row %) args)]
    (compare-values op (first values) (second values))))

(defn- join-results [probe estimate accumulate result row patterns predicates]
  (if-let [[i clause] (first (keep-indexed
                              (fn [i clause]
                                (when (ready-predicate? row clause) [i clause])) predicates))]
    (if (run-predicate row clause)
      (join-results probe estimate accumulate result row patterns
                    (into (subvec predicates 0 i) (subvec predicates (inc i))))
      result)
    (if (empty? patterns)
      (if (empty? predicates)
        (accumulate result row)
        (unsupported "unbound predicate argument" (mapv :args predicates)))
      (if-let [[i [e a v]] (choose-pattern estimate row patterns)]
        (let [terms (nth patterns i)
              remaining (into (subvec patterns 0 i) (subvec patterns (inc i)))]
          (reduce (fn [result fact]
                    (if-let [bindings (match-row row terms fact)]
                      (join-results probe estimate accumulate result bindings remaining predicates)
                      result))
                  result (probe e a v)))
        result))))

(defn- inputs [qin args]
  (let [vars (mapv (fn [input]
                     (when-not (instance? datalevin.parser.BindScalar input)
                       (unsupported "input binding" input))
                     (:symbol (:variable input))) qin)]
    (when-not (and (= '$ (first vars)) (= (count vars) (inc (count args)))
                   (every? #(instance? datalevin.parser.Variable (:variable %)) (rest qin)))
      (unsupported "inputs (expected one default database followed by scalar arguments)" vars))
    (zipmap (rest vars) args)))

(defn- minimum-var [element]
  (let [f (:fn element)
        args (:args element)]
    (when-not (and (instance? datalevin.parser.PlainSymbol f)
                   (= "min" (str (:symbol f)))
                   (= 1 (count args))
                   (instance? datalevin.parser.Variable (first args)))
      (unsupported "aggregate (expected (min ?variable))" element))
    (:symbol (first args))))

(defn- projection [find]
  (let [elements (p/find-elements find)]
    (if (some p/aggregate? elements)
      (do
        (when-not (every? p/aggregate? elements)
          (unsupported "grouped aggregate projection" elements))
        [:minimum (mapv minimum-var elements)])
      [:variables
       (mapv (fn [element]
               (when-not (instance? datalevin.parser.Variable element)
                 (unsupported "projection" element))
               (:symbol element))
             elements)])))

(defn- accumulate-minima [vars minima row]
  (if (nil? minima)
    (mapv row vars)
    (reduce-kv (fn [current i variable]
                 (let [candidate (get row variable)]
                   ;; MIN uses Clojure comparison, including JVM string ordering.
                   (if (neg? (compare candidate (nth current i)))
                     (assoc current i candidate)
                     current)))
               minima vars)))

(defn execute-with [query args probe estimate]
  (let [qm (if (map? query) query (p/query->map query))]
    (when-not (every? #{:find :in :where} (keys qm))
      (unsupported "section" (keys qm)))
    (let [{:keys [qfind qin qwhere]} (p/parse-query qm)
          clauses (mapv compile-clause qwhere)
          patterns (mapv :terms (filter #(= :pattern (:kind %)) clauses))
          predicates (filterv #(= :predicate (:kind %)) clauses)
          initial (inputs qin args)
          predicate-vars (into #{} (mapcat (fn [clause]
                                             (keep (fn [[kind x]] (when (= kind :var) x))
                                                   (:args clause))) predicates))
          pattern-vars (into #{} (mapcat (fn [terms]
                                           (keep (fn [[kind x]] (when (= kind :var) x)) terms))
                                         patterns))
          unbound-vars (seq (remove (into pattern-vars (keys initial)) predicate-vars))
          _ (when unbound-vars
              (unsupported "unbound predicate variable" (vec unbound-vars)))
          [kind vars] (projection qfind)
          result (if (= :minimum kind)
                   (if-let [minima (join-results probe estimate (partial accumulate-minima vars) nil
                                                initial patterns predicates)]
                     (list minima)
                     ())
                   (join-results probe estimate (fn [rows row] (conj rows (mapv row vars))) #{}
                                 initial patterns predicates))]
      (cond
        (instance? datalevin.parser.FindRel qfind) result
        (instance? datalevin.parser.FindTuple qfind) (first result)
        (instance? datalevin.parser.FindScalar qfind) (ffirst result)
        (instance? datalevin.parser.FindColl qfind) (mapv first result)
        :else (unsupported "find shape" qfind)))))

(defn execute [query db args]
  (execute-with query args (partial facts db) (partial candidate-count db)))
