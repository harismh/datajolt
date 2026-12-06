(ns datalevin.jolt.query.rules
  "Positive parameterized rules with a set-valued semi-naive fixed point."
  (:require [clojure.set :as set]
            [datalevin.jolt.expressions :as expr]
            [datalevin.parser :as p]))

(defn- unsupported [what form]
  (throw (ex-info (str "Unsupported Jolt rules " what) {:form form})))

(defn- term [x]
  (cond
    (instance? datalevin.parser.Variable x) [:var (:symbol x)]
    (instance? datalevin.parser.Constant x) [:constant (:value x)]
    (instance? datalevin.parser.Placeholder x) [:any nil]
    :else (unsupported "term" x)))

(defn- term-value [row [kind x]]
  (case kind :constant x :var (get row x) nil))

(defn- match-tuple [row terms tuple]
  (reduce (fn [bindings [[kind x] value]]
            (case kind
              :any bindings
              :constant (if (= x value) bindings (reduced nil))
              :var (if (contains? bindings x)
                     (if (= value (get bindings x)) bindings (reduced nil))
                     (assoc bindings x value))))
          row (map vector terms tuple)))

(defn- compile-body-clause [clause]
  (cond
    (instance? datalevin.parser.Pattern clause)
    (do
      (when-not (instance? datalevin.parser.DefaultSrc (:source clause))
        (unsupported "source" clause))
      {:kind :pattern :terms (mapv term (:pattern clause))})

    (instance? datalevin.parser.RuleExpr clause)
    (do
      (when-not (instance? datalevin.parser.DefaultSrc (:source clause))
        (unsupported "source" clause))
      {:kind :rule :name (:symbol (:name clause)) :terms (mapv term (:args clause))})

    (instance? datalevin.parser.Predicate clause)
    (let [{:keys [run vars]} (expr/compile-call (:fn clause) (:args clause))]
      {:kind :expression :run run :vars vars})

    (instance? datalevin.parser.Function clause)
    (let [binding (:binding clause)]
      (when-not (and (instance? datalevin.parser.DefaultSrc (:source clause))
                     (instance? datalevin.parser.BindScalar binding)
                     (instance? datalevin.parser.Variable (:variable binding)))
        (unsupported "function binding" clause))
      (let [{:keys [run vars]} (expr/compile-call (:fn clause) (:args clause))]
        {:kind :function :run run :vars vars
         :binding (:symbol (:variable binding))}))

    :else (unsupported "clause (positive patterns, calls, and expressions only)" clause)))

(defn- bound? [row variable] (contains? row variable))

(defn- relation-candidates [relations clause row override]
  (let [terms (:terms clause)
        tuples (if (= (:index clause) (:index override))
                 (:tuples override)
                 (get relations (:name clause)))]
    (when-not tuples
      (unsupported "call to undefined predicate" (:name clause)))
    (filterv #(match-tuple row terms %) tuples)))

(defn- clause-vars [clause]
  (if (contains? #{:pattern :rule} (:kind clause))
    (into #{} (keep (fn [[kind x]] (when (= kind :var) x)) (:terms clause)))
    (:vars clause)))

(defn- expression-row [probe row clause]
  (let [value ((:run clause) row probe)]
    (if-let [binding (:binding clause)]
      (when (some? value)
        (if (contains? row binding)
          (when (= value (get row binding)) row)
          (assoc row binding value)))
      (when value row))))

(defn- apply-source [probe row clause relations override]
  (case (:kind clause)
    :pattern
    (let [terms (:terms clause)
          values (mapv #(term-value row %) terms)
          [e a v] (into values (repeat (- 3 (count values)) nil))]
      (probe e a v))

    :rule (relation-candidates relations clause row override)

    []))

(defn- run-branch [branch probe relations delta-index delta]
  (let [clauses (mapv (fn [i source]
                        (assoc (compile-body-clause source) :index i))
                      (range) (:clauses branch))
        head-vars (p/flatten-rule-vars (:vars branch))]
    (when-not (every? symbol? head-vars)
      (unsupported "head variables" (:vars branch)))
    (letfn [(step [row remaining]
              (if-let [clause (first (filter #(contains? #{:expression :function} (:kind %))
                                             remaining))]
                (if (every? #(bound? row %) (:vars clause))
                  (if-let [next-row (expression-row probe row clause)]
                    (step next-row (into (subvec remaining 0 (.indexOf remaining clause))
                                         (subvec remaining (inc (.indexOf remaining clause)))))
                    #{})
                  (if-let [source-clause (first (filter #(contains? #{:pattern :rule} (:kind %)) remaining))]
                    (let [i (.indexOf remaining source-clause)
                          rest-clauses (into (subvec remaining 0 i) (subvec remaining (inc i)))
                          candidates (apply-source probe row source-clause relations
                                                   (when (= delta-index (:index source-clause))
                                                     {:index delta-index
                                                      :tuples (get delta (:name source-clause) #{})}))]
                      (into #{} (mapcat (fn [tuple]
                                          (if-let [bindings (match-tuple row (:terms source-clause) tuple)]
                                            (step bindings rest-clauses)
                                            #{})))
                            candidates))
                    (unsupported "unbound body variable" (clause-vars clause))))
                (if (empty? remaining)
                  (do
                    (when-not (every? #(bound? row %) head-vars)
                      (unsupported "unbound head variable" head-vars))
                    #{(mapv row head-vars)})
                  (let [candidates
                        (mapv (fn [i clause]
                                  (when (contains? #{:pattern :rule} (:kind clause))
                                  [i clause (apply-source probe row clause relations
                                                          (when (= delta-index (:index clause))
                                                            {:index delta-index
                                                             :tuples (get delta (:name clause) #{})}))]))
                              (range) remaining)
                        candidates (remove nil? candidates)
                        [_ clause tuples] (when (seq candidates)
                                            (apply min-key (comp count #(nth % 2)) candidates))]
                    (if-not clause
                      (unsupported "body clause" remaining)
                      (let [i (.indexOf remaining clause)
                            rest-clauses (into (subvec remaining 0 i) (subvec remaining (inc i)))]
                        (into #{} (mapcat (fn [tuple]
                                            (if-let [bindings (match-tuple row (:terms clause) tuple)]
                                              (step bindings rest-clauses)
                                              #{})))
                              tuples)))))))]
      (step {} clauses))))

(defn- rule-name [rule]
  (:symbol (:name rule)))

(defn- branches-by-name [rules]
  (let [parsed (p/parse-rules rules)]
    (reduce (fn [out rule]
              (assoc out (rule-name rule)
                     (mapv (fn [branch]
                             (assoc branch ::compiled (mapv compile-body-clause (:clauses branch))))
                           (:branches rule))))
            {} parsed)))

(defn evaluate
  "Compute the least fixed point of a positive rule program. `probe` reads
  base facts from the immutable snapshot and must return matching EAV tuples."
  [rule-program probe]
  (let [program (branches-by-name rule-program)
        names (keys program)
        empty-relations (zipmap names (repeat #{}))
        base (reduce-kv
               (fn [out name branches]
        (reduce (fn [out branch]
                           (if (some #(= :rule (:kind %)) (::compiled branch))
                             out
                             (update out name into
                                     (run-branch branch probe empty-relations nil {}))))
                         out branches))
               empty-relations program)]
    (loop [relations base delta base round 0]
      (when (> round 10000)
        (throw (ex-info "Jolt rule evaluation exceeded iteration limit"
                        {:round round :relations (mapv (fn [[k v]] [k (count v)]) relations)})))
      (if (every? empty? (vals delta))
        relations
        (let [derived
              (reduce-kv
                (fn [out name branches]
                  (reduce
                    (fn [out branch]
                      (let [clauses (::compiled branch)
                            recursive-indices (keep-indexed
                                                (fn [i clause]
                                                  (when (= :rule (:kind clause)) i)) clauses)]
                        (reduce
                          (fn [out index]
                            (update out name into
                                    (run-branch branch probe relations index delta)))
                          out recursive-indices)))
                    out branches))
                empty-relations program)
              next-delta (reduce-kv (fn [out name tuples]
                                      (assoc out name (set/difference tuples (get relations name #{}))))
                                    {} derived)
              next-relations (merge-with into relations next-delta)]
          (recur next-relations next-delta (inc round)))))))

(defn rule-tuples [relations name]
  (if (contains? relations name)
    (get relations name)
    (throw (ex-info "Unsupported Jolt query undefined rule" {:rule name}))))
