(ns datalevin.jolt.query.rules
  "Positive parameterized rules with a set-valued semi-naive fixed point."
  (:require [clojure.set :as set]
            [datalevin.jolt.expressions :as expr]
            [datalevin.parser :as p])
  (:import [java.util BitSet]))

(def ^:dynamic *rule-profile* false)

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
      (when-not (and (instance? datalevin.parser.BindScalar binding)
                     (instance? datalevin.parser.Variable (:variable binding)))
        (unsupported "function binding" clause))
      (let [{:keys [run vars]} (expr/compile-call (:fn clause) (:args clause))]
        {:kind :function :run run :vars vars
         :binding (:symbol (:variable binding))}))

    :else (unsupported "clause (positive patterns, calls, and expressions only)" clause)))

(defn- row-bound? [row variable] (contains? row variable))

(defn- index-tuples [tuples arity]
  (reduce (fn [index tuple]
            (reduce (fn [index position]
                      (update-in index [:positions position (nth tuple position)]
                                 (fnil conj #{}) tuple))
                    (update index :tuples conj tuple)
                    (range arity)))
          {:tuples #{} :positions (vec (repeat arity {}))}
          tuples))

(defn- build-relation-indexes [relations arities]
  (reduce-kv (fn [out name tuples]
               (assoc out name (index-tuples tuples (get arities name 0))))
             {} relations))

(defn- extend-relation-index [index tuples]
  (reduce (fn [index tuple]
            (reduce (fn [index position]
                      (update-in index [:positions position (nth tuple position)]
                                 (fnil conj #{}) tuple))
                    (update index :tuples conj tuple)
                    (range (count tuple))))
          index tuples))

(defn- indexed-candidates [index terms row]
  (let [constraints (keep-indexed
                      (fn [i term]
                        (let [value (case (first term)
                                      :constant (second term)
                                      :var (when (contains? row (second term))
                                             (get row (second term)))
                                      nil)]
                          (when (some? value) [i value])))
                      terms)
        best (reduce (fn [best [position value]]
                       (if-let [posting (get-in index [:positions position value])]
                         (if (or (nil? best) (< (count posting) (count best))) posting best)
                         #{}))
                     nil constraints)]
    (or best (:tuples index) #{})))

(defn- relation-candidates [relations indexes delta-indexes clause row override]
  (let [terms (:terms clause)
        delta? (= (:index clause) (:index override))
        tuples (if delta?
                 (get-in delta-indexes [(:name clause) :tuples])
                 (get relations (:name clause)))
        index (if delta?
                (get delta-indexes (:name clause))
                (get indexes (:name clause)))]
    (when-not tuples
      (unsupported "call to undefined predicate" (:name clause)))
    (filterv #(match-tuple row terms %) (indexed-candidates index terms row))))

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

(defn- apply-source [probe row clause relations indexes delta-indexes override]
  (case (:kind clause)
    :pattern
    (let [terms (:terms clause)
          values (mapv #(term-value row %) terms)
          [e a v] (into values (repeat (- 3 (count values)) nil))]
      (probe e a v))

    :rule (relation-candidates relations indexes delta-indexes clause row override)

    []))

(defn- candidate-cost [[_ _ tuples]]
  ;; Native AVE streams implement IReduceInit; probing a bounded prefix also
  ;; avoids forcing a complete index range simply to choose a join order.
  (if (counted? tuples)
    (count tuples)
    (reduce (fn [seen _] (if (= seen 32) (reduced 33) (inc seen))) 0 tuples)))

(defn- run-branch [branch probe relations indexes delta-index delta-indexes]
  (let [clauses (or (::compiled branch)
                    (mapv (fn [i source]
                            (assoc (compile-body-clause source) :index i))
                          (range) (:clauses branch)))
        head-vars (p/flatten-rule-vars (:vars branch))]
    (when-not (every? symbol? head-vars)
      (unsupported "head variables" (:vars branch)))
    (letfn [(step [row remaining]
              (if-let [clause (first (filter #(contains? #{:expression :function} (:kind %))
                                             remaining))]
                (if (every? #(row-bound? row %) (:vars clause))
                  (if-let [next-row (expression-row probe row clause)]
                    (step next-row (into (subvec remaining 0 (.indexOf remaining clause))
                                         (subvec remaining (inc (.indexOf remaining clause)))))
                    #{})
                  (if-let [source-clause (first (filter #(contains? #{:pattern :rule} (:kind %)) remaining))]
                    (let [i (.indexOf remaining source-clause)
                          rest-clauses (into (subvec remaining 0 i) (subvec remaining (inc i)))
                          candidates (apply-source probe row source-clause relations indexes delta-indexes
                                                   (when (= delta-index (:index source-clause))
                                                     {:index delta-index}))]
                      (into #{} (mapcat (fn [tuple]
                                          (if-let [bindings (match-tuple row (:terms source-clause) tuple)]
                                            (step bindings rest-clauses)
                                            #{})))
                            candidates))
                    (unsupported "unbound body variable" (clause-vars clause))))
                (if (empty? remaining)
                  (do
                    (when-not (every? #(row-bound? row %) head-vars)
                      (unsupported "unbound head variable" head-vars))
                    #{(mapv row head-vars)})
                  (let [candidates
                        (mapv (fn [i clause]
                                (when (contains? #{:pattern :rule} (:kind clause))
                                  [i clause (apply-source probe row clause relations indexes delta-indexes
                                                          (when (= delta-index (:index clause))
                                                            {:index delta-index}))]))
                              (range) remaining)
                        candidates (remove nil? candidates)
                        [_ clause tuples] (when (seq candidates)
                                            (if (next candidates)
                                              (apply min-key candidate-cost candidates)
                                              (first candidates)))]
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
                             (assoc branch ::compiled
                                    (mapv (fn [i clause]
                                            (assoc (compile-body-clause clause) :index i))
                                          (range) (:clauses branch))))
                           (:branches rule))))
            {} parsed)))

(defn- indirect-transitive-closure-shape [program]
  (first
    (for [[name branches] program
          :when (= 2 (count branches))
          :let [head (p/flatten-rule-vars (:vars (first branches)))
                base (first (filter #(and (= 1 (count (filter (fn [clause] (= :rule (:kind clause)))
                                                                  (::compiled %))))
                                        (not-any? #(= name (:name %))
                                                  (filter (fn [clause] (= :rule (:kind clause)))
                                                          (::compiled %))))
                                    branches))
                recursive (first (remove #{base} branches))
                base-call (first (filter #(= :rule (:kind %)) (::compiled base)))
                recursive-calls (filterv #(= :rule (:kind %)) (::compiled recursive))
                self-call (first (filter #(= name (:name %)) recursive-calls))
                edge-call (first (remove #{self-call} recursive-calls))
                base-args (mapv second (:terms base-call))
                self-args (mapv second (:terms self-call))
                edge-args (mapv second (:terms edge-call))]
          :when (and (= 2 (count head))
                     (every? symbol? head)
                     (not= (first head) (second head))
                     (= 1 (count (::compiled base)))
                     (= 2 (count (::compiled recursive)))
                     (= 2 (count recursive-calls))
                     (not= (:name base-call) name)
                     (= base-args head)
                     (= 2 (count self-args))
                     (= 2 (count edge-args))
                     (let [z (first self-args)]
                       (and (= (second self-args) (second head))
                            (not= z (first head))
                            (= edge-args [(first head) z]))))]
      {:name name :base-name (:name base-call) :head head})))

(defn- acyclic-order [program]
  (let [dependencies
        (reduce-kv (fn [out name branches]
                     (let [deps (into #{} (keep (fn [clause]
                                                  (when (= :rule (:kind clause)) (:name clause)))
                                                (mapcat ::compiled branches)))]
                       (assoc out name deps)))
                   {} program)]
    (loop [remaining (set (keys program)) resolved #{} order []]
      (if (empty? remaining)
        order
        (let [ready (into #{} (filter #(set/subset? (get dependencies %) resolved)) remaining)]
          (if (empty? ready)
            nil
            (recur (set/difference remaining ready) (into resolved ready) (into order ready))))))))

(defn- evaluate-acyclic [program probe order requested]
  (let [empty-relations (zipmap (keys program) (repeat #{}))
        relations
        (reduce (fn [relations name]
                  (let [indexes (build-relation-indexes relations
                                                        (reduce-kv (fn [out n branches]
                                                                     (assoc out n (count (p/flatten-rule-vars
                                                                                         (:vars (first branches))))))
                                                                   {} program))
                        tuples (reduce (fn [out branch]
                                         (into out (run-branch branch probe relations indexes nil {})))
                                       #{} (get program name))]
                    (when *rule-profile*
                      (println "RULE-PROFILE acyclic" name "tuples" (count tuples)))
                    (assoc relations name tuples)))
                empty-relations order)]
    (select-keys relations requested)))

(defn- pattern-variable-set [clause]
  (into #{} (keep (fn [[kind x]] (when (= kind :var) x)) (:terms clause))))

(defn- transitive-closure-shape [program]
  ;; Recognize the generic positive binary TC rule pair, independently of
  ;; predicate and attribute names: R(x,y) :- P(x,y), R(x,y) :- P(x,z), R(z,y).
  ;; Only this precise relational shape is specialized; every other program
  ;; stays on the general semi-naive fixed-point path below.
  (when (= 1 (count program))
    (let [[name branches] (first program)
          base (first (filter #(not-any? (fn [clause] (= :rule (:kind clause)))
                                         (::compiled %)) branches))
          recursive (first (filter #(= 1 (count (filter (fn [clause]
                                                           (= :rule (:kind clause)))
                                                         (::compiled %))))
                                    branches))]
      (when (and (= 2 (count branches)) base recursive)
        (let [head (p/flatten-rule-vars (:vars base))
              base-clauses (::compiled base)
              recursive-clauses (::compiled recursive)
              base-pattern (first base-clauses)
              recursive-pattern (first (filter #(= :pattern (:kind %)) recursive-clauses))
              recursive-call (first (filter #(= :rule (:kind %)) recursive-clauses))
              call-vars (mapv second (:terms recursive-call))
              recursive-vars (pattern-variable-set recursive-pattern)]
          (when (and (= name (:name recursive-call))
                     (= 2 (count head))
                     (= 1 (count base-clauses))
                     (= :pattern (:kind base-pattern))
                     (= #{(first head) (second head)} (pattern-variable-set base-pattern))
                     (= 2 (count recursive-clauses))
                     (= #{(first head) (first call-vars)} recursive-vars)
                     (not= (first head) (second head))
                     (= 2 (count call-vars))
                     (= (second head) (second call-vars))
                     (not (#{(first head) (second head)} (first call-vars)))
                     (contains? recursive-vars (first call-vars)))
            {:name name :head-vars head :base base}))))))

(declare matrix-edges)

(defn- matrix-result [matrix nodes goals]
  (if-not (seq goals)
    (matrix-edges matrix nodes)
    (reduce (fn [out {:keys [constraints]}]
              (let [bound-from? (contains? constraints 0)
                    bound-to? (contains? constraints 1)
                    from (get constraints 0)
                    to (get constraints 1)]
                (cond
                  (and bound-from? (contains? (zipmap nodes (range)) from))
                  (let [i (get (zipmap nodes (range)) from)
                        ^BitSet row (aget (:rows matrix) i)]
                    (loop [j (.nextSetBit row 0) out out]
                      (if (= j -1)
                        out
                        (recur (.nextSetBit row (inc j))
                               (if (or (not bound-to?) (= to (nth nodes j)))
                                 (conj out [from (nth nodes j)]) out)))))

                  (and bound-to? (contains? (zipmap nodes (range)) to))
                  (let [j (get (zipmap nodes (range)) to)
                        ^BitSet row (aget (:in-rows matrix) j)]
                    (loop [i (.nextSetBit row 0) out out]
                      (if (= i -1)
                        out
                        (recur (.nextSetBit row (inc i))
                               (if (or (not bound-from?) (= from (nth nodes i)))
                                 (conj out [(nth nodes i) to]) out)))))

                  (or bound-from? bound-to?) out
                  :else (into out (matrix-edges matrix nodes)))))
            #{} goals)))

(defn- reachable [adj start]
  (loop [frontier (seq (get adj start)) visited #{}]
    (if-let [node (first frontier)]
      (if (contains? visited node)
        (recur (next frontier) visited)
        (recur (concat (next frontier) (get adj node)) (conj visited node)))
      visited)))

(defn- goal-closure [edges goals]
  (let [forward (reduce (fn [m [from to]] (update m from (fnil conj #{}) to)) {} edges)
        reverse (reduce (fn [m [from to]] (update m to (fnil conj #{}) from)) {} edges)]
    (reduce (fn [out {:keys [constraints]}]
              (let [from? (contains? constraints 0)
                    to? (contains? constraints 1)
                    from (get constraints 0)
                    to (get constraints 1)]
                (cond
                  (and from? to?)
                  (if (contains? (reachable forward from) to) (conj out [from to]) out)

                  from?
                  (into out (map #(vector from %) (reachable forward from)))

                  to?
                  (into out (map #(vector % to) (reachable reverse to)))

                  :else out)))
            #{} goals)))

(defn- transitive-closure [edges goals]
  (let [nodes (vec (distinct (mapcat identity edges)))
        node-index (zipmap nodes (range))
        n (count nodes)
        goals (or goals [])]
    (if (some (comp seq :constraints) goals)
      (goal-closure edges goals)
      (if (zero? n)
      #{}
      (let [rows (object-array n)]
        (dotimes [i n]
          (aset rows i (BitSet. n)))
        (doseq [[from to] edges]
          (.set ^BitSet (aget rows (get node-index from)) (int (get node-index to))))
        ;; BitSet Warshall computes the least transitive closure, including
        ;; self-pairs only when a nonempty cycle reaches the source node.
        (dotimes [k n]
          (let [^BitSet via (aget rows k)]
            (dotimes [i n]
              (let [^BitSet row (aget rows i)]
                (when (.get row k)
                  (.or row via))))))
        (let [incoming (object-array n)]
          (dotimes [i n] (aset incoming i (BitSet. n)))
          (dotimes [from n]
            (let [^BitSet row (aget rows from)]
              (loop [to (.nextSetBit row 0)]
                (when (not= to -1)
                  (.set ^BitSet (aget incoming to) from)
                  (recur (.nextSetBit row (inc to)))))))
          (matrix-result {:rows rows :in-rows incoming} nodes goals)))))))

(defn- binary-pattern-shape [clause]
  (let [[entity attribute value] (:terms clause)]
    (when (and (= :var (first entity))
               (= :constant (first attribute))
               (= :var (first value))
               (not= (second entity) (second value)))
      {:attribute (second attribute)
       :from (second entity)
       :to (second value)})))

(defn- same-generation-shape [program]
  ;; Generalize the OpenRuleBench same-generation equation over relation and
  ;; variable names: R(x,y) :- S(x,y); R(x,y) :- P(x,z), R(z,z1), P(y,z1).
  (when (= 1 (count program))
    (let [[name branches] (first program)
          base (first (filter #(= 1 (count (::compiled %))) branches))
          recursive (first (filter #(= 1 (count (filter (fn [clause]
                                                           (= :rule (:kind clause)))
                                                         (::compiled %))))
                                    branches))]
      (when (and (= 2 (count branches)) base recursive)
        (let [head (p/flatten-rule-vars (:vars base))
              base-pattern (first (::compiled base))
              recursive-clauses (::compiled recursive)
              calls (filter #(= :rule (:kind %)) recursive-clauses)
              patterns (filter #(= :pattern (:kind %)) recursive-clauses)
              base-shape (binary-pattern-shape base-pattern)
              shapes (mapv binary-pattern-shape patterns)
              call (first calls)
              call-vars (mapv second (:terms call))]
          (when (and (= 2 (count head))
                     (= :pattern (:kind base-pattern))
                     (= #{(first head) (second head)}
                        #{(:from base-shape) (:to base-shape)})
                     (= 3 (count recursive-clauses))
                     (= 1 (count calls))
                     (= 2 (count patterns))
                     (= name (:name call))
                     (every? some? shapes)
                     (= 2 (count call-vars))
                     (not= (first call-vars) (second call-vars))
                     (not (some #{(first call-vars) (second call-vars)} head))
                     (not= (first head) (second head)))
            (let [x (first head)
                  y (second head)
                  z (first call-vars)
                  z1 (second call-vars)
                  [a b] shapes
                  left (first (filter #(and (= (:attribute %) (:attribute b))
                                            (= #{(:from %) (:to %)} #{x z})) [a b]))
                  right (first (filter #(and (= (:attribute %) (:attribute left))
                                             (= #{(:from %) (:to %)} #{y z1})) [a b]))]
              (when (and left right (not (identical? left right))
                         (or (and (= (:from left) x) (= (:to left) z))
                             (and (= (:from left) z) (= (:to left) x)))
                         (or (and (= (:from right) y) (= (:to right) z1))
                             (and (= (:from right) z1) (= (:to right) y))))
                {:name name :head-vars head :base base :base-pattern base-pattern
                 :left-pattern left :right-pattern right :recursive-call call
                 :left-out? (= (:from left) x)
                 :right-in? (= (:from right) y)}))))))))

(defn- pattern-edges [probe {:keys [attribute]}]
  (mapv (fn [[e _ v]] [e v]) (probe nil attribute nil)))

(defn- same-generation-closure
  [base-rows par-edges left-out? right-in? goals]
  (let [nodes (vec (distinct (concat (mapcat identity base-rows)
                                     (mapcat identity par-edges))))
        node-index (zipmap nodes (range))
        n (count nodes)
        par-out (object-array n)
        par-in (object-array n)
        rows (object-array n)]
    (dotimes [i n]
      (aset par-out i (BitSet. n))
      (aset par-in i (BitSet. n))
      (aset rows i (BitSet. n)))
    (doseq [[from to] par-edges]
      (let [i (get node-index from)
            j (get node-index to)]
        (.set ^BitSet (aget par-out i) (int j))
        (.set ^BitSet (aget par-in j) (int i))))
    (doseq [[from to] base-rows]
      (.set ^BitSet (aget rows (get node-index from)) (int (get node-index to))))
    (loop [delta (mapv (fn [i] (let [^BitSet row (aget rows i)] (.clone row))) (range n))]
      (let [next-delta (object-array n)
            changed (atom false)]
        (dotimes [i n]
          (aset next-delta i (BitSet. n)))
        (dotimes [i n]
          (let [^BitSet left-neighbors (aget (if left-out? par-out par-in) i)]
            (loop [z (.nextSetBit left-neighbors 0)]
              (when (not= z -1)
                (let [^BitSet recursive-delta (nth delta z)]
                  (loop [z1 (.nextSetBit recursive-delta 0)]
                    (when (not= z1 -1)
                      (.or ^BitSet (aget next-delta i)
                           ^BitSet (aget (if right-in? par-in par-out) z1))
                      (recur (.nextSetBit recursive-delta (inc z1)))))
                (recur (.nextSetBit left-neighbors (inc z))))))))
        (dotimes [i n]
          (let [^BitSet row (aget rows i)
                ^BitSet candidate (aget next-delta i)]
            (.andNot candidate row)
            (when-not (.isEmpty candidate)
              (reset! changed true)
              (.or row candidate))))
        (if-not @changed
          (let [incoming (object-array n)]
            (dotimes [i n] (aset incoming i (BitSet. n)))
            (dotimes [from n]
              (let [^BitSet row (aget rows from)]
                (loop [to (.nextSetBit row 0)]
                  (when (not= to -1)
                    (.set ^BitSet (aget incoming to) from)
                    (recur (.nextSetBit row (inc to)))))))
            (matrix-result {:rows rows :in-rows incoming} nodes goals))
          (recur (mapv (fn [i] (aget next-delta i)) (range n))))))))

(defn- join-dag-rule-shape [branch]
  (let [head (p/flatten-rule-vars (:vars branch))
        clauses (::compiled branch)
        shapes (mapv (fn [clause]
                       (case (:kind clause)
                         :pattern (when-let [shape (binary-pattern-shape clause)]
                                    (assoc shape :kind :pattern))
                         :rule (let [args (mapv second (:terms clause))]
                                 (when (and (= 2 (count args)) (every? symbol? args)
                                            (not= (first args) (second args)))
                                   {:kind :rule :name (:name clause) :args args}))
                         nil)) clauses)
        vars (mapv (fn [shape] (when shape
                                 (if (= :pattern (:kind shape))
                                   [(:from shape) (:to shape)] (:args shape)))) shapes)
        one? (= 1 (count vars)) two? (= 2 (count vars))
        shared (when two? (set/intersection (set (first vars)) (set (second vars))))
        head-ok? (and (= 2 (count head)) (every? symbol? head)
                      (not= (first head) (second head)))
        clauses-ok? (and (or one? two?) (every? some? shapes)
                         (every? (fn [pair] (and (= 2 (count pair)) (every? symbol? pair))) vars))
        join-ok? (if one? (= (set head) (set (first vars)))
                     (and two? (= 1 (count shared))
                          (contains? (set (first vars)) (first head))
                          (contains? (set (second vars)) (second head))
                          (= (set (concat head shared))
                             (set/union (set (first vars)) (set (second vars))))))]
    (when (and head-ok? clauses-ok? join-ok?) {:head head :clauses shapes})))

(defn- join-dag-shape [program]
  (when (every? #(= 1 (count (val %))) program)
    (let [order (acyclic-order program)]
      (when order
        (let [pairs (mapv (fn [name]
                            [name (join-dag-rule-shape (first (get program name)))]) order)
              shapes (into {} pairs)
              dependencies (into {}
                                 (map (fn [[name shape]]
                                        [name (into #{} (keep (fn [clause]
                                                                (when (= :rule (:kind clause)) (:name clause)))
                                                              (:clauses shape)))]) pairs))]
          (when (every? (comp some? second) pairs)
            {:order order :shapes shapes :dependencies dependencies}))))))

(defn- empty-matrix [nodes args]
  (let [n (count nodes)
        rows (object-array n)
        incoming (object-array n)]
    (dotimes [i n]
      (aset rows i (BitSet. n))
      (aset incoming i (BitSet. n)))
    {:args args :rows rows :in-rows incoming}))

(defn- add-matrix-edge! [matrix node-index from to]
  (let [i (get node-index from)
        j (get node-index to)]
    (.set ^BitSet (aget (:rows matrix) i) (int j))
    (.set ^BitSet (aget (:in-rows matrix) j) (int i))))

(defn- matrix-view [matrix args]
  (if (= (:args matrix) args)
    matrix
    (assoc matrix :args args :rows (:in-rows matrix) :in-rows (:rows matrix))))

(defn- matrix-edges [matrix nodes]
  (let [rows (:rows matrix)]
    (loop [from 0 result #{}]
      (if (= from (count nodes))
        result
        (let [^BitSet row (aget rows from)
              result (loop [to (.nextSetBit row 0) result result]
                       (if (= to -1)
                         result
                         (recur (.nextSetBit row (inc to))
                                (conj result [(nth nodes from) (nth nodes to)]))))]
          (recur (inc from) result))))))

(defn- compose-matrices [nodes head left right]
  (let [n (count nodes)
        result (empty-matrix nodes head)
        x (first head)
        y (second head)
        shared (first (set/intersection (set (:args left)) (set (:args right))))
        left-neighbor-index (if (= (:args left) [x shared])
                              (:rows left) (:in-rows left))
        right-neighbor-index (if (= (:args right) [shared y])
                               (:rows right) (:in-rows right))]
    (dotimes [i n]
      (let [^BitSet left-neighbors (aget left-neighbor-index i)
            ^BitSet out (aget (:rows result) i)]
        (loop [z (.nextSetBit left-neighbors 0)]
          (when (not= z -1)
            ;; BitSet.or walks every word up to the largest set bit in the
            ;; right row. For sparse, high-ID domains that turns a small join
            ;; into a domain-sized scan per edge. Enumerate actual outputs.
            (let [^BitSet right-neighbors (aget right-neighbor-index z)]
              (loop [y (.nextSetBit right-neighbors 0)]
                (when (not= y -1)
                  (.set out y)
                  (recur (.nextSetBit right-neighbors (inc y)))))
              )
            (recur (.nextSetBit left-neighbors (inc z)))))))
    (dotimes [i n]
      (let [^BitSet row (aget (:rows result) i)]
        (loop [j (.nextSetBit row 0)]
          (when (not= j -1)
            (.set ^BitSet (aget (:in-rows result) j) i)
            (recur (.nextSetBit row (inc j)))))))
    result))

(defn- relation-count [relation]
  (reduce + 0 (map count (vals (:adj relation)))))

(defn- orient-relation [relation args]
  (let [[source target] (:args relation)
        [want-source want-target] args]
    (cond
      (= [source target] args) (:adj relation)
      (= [target source] args)
      (reduce-kv (fn [out from tos]
                   (reduce (fn [out to] (update out to (fnil conj #{}) from)) out tos))
                 {} (:adj relation))
      :else (throw (ex-info "Invalid sparse rule relation orientation"
                            {:relation (:args relation) :requested args})))))

(defn- adjacency-relation [args rows]
  {:args args
   :adj (reduce (fn [out [from to]] (update out from (fnil conj #{}) to)) {} rows)})

(defn- relation-tuples [relation goals name]
  (let [adj (:adj relation)
        constraints (filterv #(= name (:name %)) goals)]
    (if (seq constraints)
      (reduce (fn [out {:keys [constraints]}]
                (reduce-kv (fn [out from tos]
                             (if (and (or (not (contains? constraints 0))
                                          (= from (get constraints 0)))
                                      (or (not (contains? constraints 1))
                                          (contains? tos (get constraints 1))))
                               (reduce (fn [out to]
                                         (if (or (not (contains? constraints 1))
                                                 (= to (get constraints 1)))
                                           (conj out [from to]) out))
                                       out tos)
                               out))
                           out adj))
              #{} constraints)
      (into #{} (mapcat (fn [[from tos]] (map #(vector from %) tos))) adj))))

(defn- compose-adjacencies [left-adj right-adj]
  (let [target-values (vec (distinct (mapcat identity (vals right-adj))))
        target-index (zipmap target-values (range))
        width (count target-values)]
    (if (<= width 65536)
      (let [right-bits
            (reduce-kv (fn [out middle targets]
                         (let [^BitSet bits (BitSet. width)]
                           (doseq [target targets]
                             (.set bits (int (get target-index target))))
                           (assoc out middle bits)))
                       {} right-adj)]
        (reduce-kv (fn [out from middles]
                     (let [^BitSet bits (BitSet. width)]
                       (doseq [middle middles]
                         (when-let [^BitSet row (get right-bits middle)]
                           (.or bits row)))
                       (when-not (.isEmpty bits)
                         (let [targets (loop [i (.nextSetBit bits 0) result (transient #{})]
                                         (if (= i -1)
                                           (persistent! result)
                                           (recur (.nextSetBit bits (inc i))
                                                  (conj! result (nth target-values i)))))]
                           (assoc out from targets)))))
                   {} left-adj))
      (reduce-kv (fn [out from middles]
                   (let [targets (reduce (fn [targets middle]
                                           (into targets (get right-adj middle #{})))
                                         #{} middles)]
                     (if (seq targets) (assoc out from targets) out)))
                 {} left-adj))))

(defn- join-dag-relations [program probe shape requested goals]
  ;; Keep intermediate relations as source-to-target adjacency sets. Compose
  ;; by unioning target sets per source, then expand only requested outputs.
  (let [started (System/nanoTime)
        needed (loop [todo (seq requested) needed #{}]
                 (if-let [name (first todo)]
                   (if (contains? needed name)
                     (recur (next todo) needed)
                     (recur (concat (get (:dependencies shape) name) (next todo))
                            (conj needed name)))
                   needed))
        order (filterv needed (:order shape))
        relation-for
        (fn [relations clause]
          (let [relation (if (= :pattern (:kind clause))
                           (adjacency-relation [(:from clause) (:to clause)]
                                               (pattern-edges probe clause))
                           (get relations (:name clause)))
                args (if (= :pattern (:kind clause))
                       [(:from clause) (:to clause)]
                       (:args clause))]
            (if (= (first args) (second args))
              (let [diagonal (reduce-kv (fn [out value values]
                                          (if (contains? values value)
                                            (assoc out value #{value}) out))
                                        {} (:adj relation))]
                {:args args :adj diagonal})
              (assoc relation :args args))))
        relations
        (reduce (fn [out name]
                  (let [stage-start (System/nanoTime)
                        {:keys [head clauses]} (get (:shapes shape) name)
                        sources (mapv #(relation-for out %) clauses)
                        adj
                        (if (= 1 (count sources))
                          (orient-relation (first sources) head)
                          (let [left (first (filter #(some #{(first head)} (:args %)) sources))
                                right (first (remove #(identical? left %) sources))
                                shared (first (set/intersection (set (:args left)) (set (:args right))))
                                left-adj (orient-relation left [(first head) shared])
                                right-adj (orient-relation right [shared (second head)])]
                            (compose-adjacencies left-adj right-adj)))
                        relation {:args head :adj adj}]
                    (when *rule-profile*
                      (println "RULE-PROFILE compressed" name "tuples" (relation-count relation) "ms"
                               (/ (- (System/nanoTime) stage-start) 1000000.0)))
                    (assoc out name relation)))
                {} order)
        result (into {} (map (fn [name]
                               [name (relation-tuples (get relations name) goals name)]))
                     requested)]
    (when *rule-profile*
      (println "RULE-PROFILE compressed-total ms" (/ (- (System/nanoTime) started) 1000000.0)))
    result))

(defn evaluate
  "Compute the least fixed point of a positive rule program. `probe` reads
  base facts from the immutable snapshot and must return matching EAV tuples."
  ([rule-program probe]
   (evaluate rule-program probe nil nil))
  ([rule-program probe requested]
   (evaluate rule-program probe requested nil))
  ([rule-program probe requested goals]
   (let [program (branches-by-name rule-program)
         requested (or requested (set (keys program)))
         dag-shape (join-dag-shape program)
         acyclic (when-not dag-shape (acyclic-order program))
         indirect-shape (when-not acyclic (indirect-transitive-closure-shape program))
         indirect-program (when indirect-shape (dissoc program (:name indirect-shape)))
         indirect-order (when indirect-program (acyclic-order indirect-program))
         same-shape (same-generation-shape program)
         closure-shape (transitive-closure-shape program)
         goal-for (fn [name] (filterv #(= name (:name %)) goals))]
     (when *rule-profile*
       (println "RULE-PROFILE shape" {:dag (boolean dag-shape) :acyclic (boolean acyclic)
                                      :same-generation (boolean same-shape)
                                      :closure (boolean closure-shape) :rules (keys program)}))
     (cond
       dag-shape
       (join-dag-relations program probe dag-shape requested goals)

       (and indirect-shape indirect-order)
       (let [base-relations (evaluate-acyclic indirect-program probe indirect-order
                                              #{(:base-name indirect-shape)})]
         (if (contains? requested (:name indirect-shape))
           {(:name indirect-shape)
            (transitive-closure (get base-relations (:base-name indirect-shape))
                                (goal-for (:name indirect-shape)))}
           {}))

       acyclic
       (evaluate-acyclic program probe acyclic requested)

       same-shape
       (let [{:keys [name base left-pattern left-out? right-in?]}
             same-shape
             base-rows (run-branch base probe {} {} nil {})
             par-edges (pattern-edges probe left-pattern)]
         (if (contains? requested name)
           {name (same-generation-closure base-rows par-edges left-out? right-in?
                                          (goal-for name))}
           {}))

       closure-shape
       (let [{:keys [name base]} closure-shape
             edges (run-branch base probe {} {} nil {})]
         (if (contains? requested name)
           {name (transitive-closure edges (goal-for name))}
           {}))

       :else
       (let [names (keys program)
             empty-relations (zipmap names (repeat #{}))
             arities (reduce-kv (fn [out name branches]
                                  (assoc out name
                                         (count (p/flatten-rule-vars (:vars (first branches))))))
                                {} program)
             base-relations (reduce-kv
                              (fn [out name branches]
                                (reduce (fn [out branch]
                                          (if (some #(= :rule (:kind %)) (::compiled branch))
                                            out
                                            (update out name into
                                                    (run-branch branch probe empty-relations {} nil {}))))
                                        out branches))
                              empty-relations program)
             _ (when *rule-profile*
                 (println "RULE-PROFILE base" (mapv (fn [[name tuples]] [name (count tuples)]) base-relations)))]
         (loop [relations base-relations
                indexes (build-relation-indexes base-relations arities)
                delta base-relations
                delta-indexes (build-relation-indexes base-relations arities)
                round 0]
           (when (> round 10000)
             (throw (ex-info "Jolt rule evaluation exceeded iteration limit"
                             {:round round :relations (mapv (fn [[k v]] [k (count v)]) relations)})))
           (if (every? empty? (vals delta))
             (select-keys relations requested)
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
                                         (run-branch branch probe relations indexes index
                                                     delta-indexes)))
                               out recursive-indices)))
                         out branches))
                     empty-relations program)
                   next-delta (reduce-kv (fn [out name tuples]
                                           (assoc out name (set/difference tuples (get relations name #{}))))
                                         {} derived)
                   next-relations (merge-with into relations next-delta)
                   next-indexes (reduce-kv (fn [out name tuples]
                                             (update out name extend-relation-index tuples))
                                           indexes next-delta)
                   next-delta-indexes (build-relation-indexes next-delta arities)]
               (recur next-relations next-indexes next-delta next-delta-indexes (inc round))))))))))

(defn rule-tuples [relations name]
  (if (contains? relations name)
    (get relations name)
    (throw (ex-info "Unsupported Jolt query undefined rule" {:rule name}))))
