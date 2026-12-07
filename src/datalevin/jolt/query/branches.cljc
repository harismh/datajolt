(ns datalevin.jolt.query.branches
  "Scope and projection of nested Datalog disjunction and negation."
  (:require [clojure.set :as set]
            [datalevin.parser :as p]))

(defn logical? [node]
  (or (instance? datalevin.parser.Or node) (instance? datalevin.parser.Not node)))

(defn- symbols [node]
  (into #{} (map :symbol) (p/collect-vars-distinct node)))

(defn- deterministic-clause? [node]
  (or (instance? datalevin.parser.Pattern node)
      (and (or (instance? datalevin.parser.Predicate node) (instance? datalevin.parser.Function node))
           (contains? '#{= not= != < <= > >= ground} (get-in node [:fn :symbol]))
           (every? (fn [arg] (or (instance? datalevin.parser.Variable arg)
                                 (instance? datalevin.parser.Constant arg))) (:args node)))))

(defn compile-branch [node]
  (let [negative? (instance? datalevin.parser.Not node)
        form (p/source node)
        branches (if negative? [(:clauses node)]
                     (mapv #(if (instance? datalevin.parser.And %) (:clauses %) [%]) (:clauses node)))
        body (drop (if (#{'or-join 'not-join} (first form)) 2 1) form)
        bodies (if negative? [body] (map #(if (and (seq? %) (= 'and (first %))) (rest %) [%]) body))
        required (into #{} (map :symbol) (get-in node [:rule-vars :required]))
        exposed (if negative? (into #{} (map :symbol) (:vars node)) (symbols (:rule-vars node)))]
    (when-not (instance? datalevin.parser.DefaultSrc (:source node))
      (throw (ex-info "Expected the default source for nested clauses" {:form form})))
    {:kind :expression :logical (first form) :required required :exposed exposed
     :vars required :bindings (if negative? #{} exposed)
     :branches (mapv (fn [nodes forms] {:where (vec forms) :variables (symbols nodes)
                                                :pattern-vars (mapv symbols (filter #(instance? datalevin.parser.Pattern %) nodes))
                                                :deterministic? (every? deterministic-clause? nodes)}) branches bodies)
     :plans (atom {})}))

(defn- equality-value [required target form]
  (when (and (vector? form) (= 1 (count form)) (seq? (first form)))
    (let [[operator left right :as call] (first form)]
      (when (and (seq? call) (= '= operator) (= 3 (count call)))
        (let [value (cond (= left target) right (= right target) left)]
          (cond
            (and (symbol? value) (not= value target) (contains? required value)) [:var value]
            (or (string? value) (boolean? value) (number? value) (keyword? value)
                (char? value) (instance? java.util.Date value)) [:constant value]))))))

(defn- finite-domain [op required branches]
  ;; A correlated variable has a finite domain only if each arm requires equality.
  (when (and (#{'or 'or-join} op) (<= 2 (count branches) 8) (every? :deterministic? branches))
    (some (fn [variable]
            (let [values (mapv (fn [{:keys [where]}]
                                 (some #(equality-value required variable %) where))
                               branches)]
              (when (every? some? values)
                {:variable variable :values values})))
          (sort required))))

(defn scope [clause available]
  (if-let [op (:logical clause)]
    (let [{:keys [required exposed branches]} clause
          correlated (set/intersection exposed available)
          required (case op not-join exposed (set/union correlated required))
          free (set/difference exposed required)]
      (when-not (set/subset? required available)
        (throw (ex-info "Insufficient bindings for nested query clause"
                        {:missing (set/difference required available)})))
      (when (and (= op 'not) (empty? correlated))
        (throw (ex-info "A negation must share a bound query variable" {:variables exposed})))
      (when (#{'or 'or-join} op)
        (doseq [{:keys [variables]} branches]
          (when-not (set/subset? free variables)
            (throw (ex-info "Disjunction branches must expose the same free variables"
                            {:missing (set/difference free variables)})))))
      (let [finite (finite-domain op required branches)]
        (cond-> (assoc clause :vars required)
          finite (assoc :finite-domain finite))))
    clause))

(defn- anti-members [clause inputs rules prepare execute cache]
  (let [{:keys [deterministic? pattern-vars where]} (first (:branches clause))
        correlated (:vars clause)
        globals (set (keys inputs))]
    ;; All correlation keys must be independently produced by the inner relation.
    ;; A separate anchored datom prevents an accidental global table scan.
    (when (and deterministic? (= 'not-join (:logical clause)) (seq correlated)
               (not-any? globals correlated)
               (set/subset? correlated (into #{} cat pattern-vars))
               (some #(and (empty? (set/intersection correlated %))
                           (seq (set/intersection globals %))) pattern-vars))
      (let [key (:plans clause)]
        (if-let [cached (find @cache key)]
          (val cached)
          (let [columns (vec (sort correlated))
                args (vec (sort globals))
                sub-plan (assoc (prepare {:find columns :in (into (if rules '[$ %] '[$]) args)
                                          :where where}) :bounded-members? true)
                result (execute sub-plan (into (if rules [rules] []) (map inputs args)))]
            (when (>= (count @cache) 8) (vreset! cache {}))
            (vswap! cache assoc key result)
            result))))))

(defn rows [clause outer inputs rules prepare execute cache anti-cache]
  (let [{:keys [logical exposed branches plans]} clause
        negative? (#{'not 'not-join} logical)
        shared (merge inputs (select-keys outer (:vars clause)))
        args (vec (sort (keys shared)))
        find-vars (vec (sort (if negative? (:vars clause) exposed)))
        emit (fn [i {:keys [where deterministic?]}]
               (let [key [i args find-vars (some? rules)]
                     template (or (get @plans key)
                                  (let [q (prepare {:find find-vars
                                                    :in (into (if rules '[$ %] '[$]) args)
                                                    :where where})]
                                    (let [plan (cond-> q (and negative? deterministic?) (assoc :existence-only? true))]
                                      (swap! plans assoc key plan)
                                      plan)))]
                 (let [values (mapv shared args)
                       cache-key (when deterministic? [plans i values])]
                   (if-let [entry (and cache-key (find @cache cache-key))]
                     (val entry)
                     (let [tuples (execute template (into (if rules [rules] []) values))]
                       (when (and cache-key (counted? tuples) (<= (count tuples) 128))
                         (when (= (count @cache) 1024) (vreset! cache {}))
                         (vswap! cache assoc cache-key tuples))
                       tuples)))))]
    (if negative?
      (let [members (anti-members clause inputs rules prepare execute anti-cache)]
        (if (set? members)
          (when-not (contains? members (mapv outer find-vars)) [outer])
          (when (empty? (emit 0 (first branches))) [outer])))
      (into #{} (mapcat (fn [[i branch]]
                          (keep (fn [tuple]
                                  (let [added (zipmap find-vars tuple)]
                                    (when (every? (fn [[v x]] (or (not (contains? outer v)) (= x (get outer v)))) added)
                                      (merge outer added))))
                                (emit i branch))))
            (map-indexed vector branches)))))
