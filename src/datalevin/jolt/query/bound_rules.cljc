(ns datalevin.jolt.query.bound-rules
  "Push correlated head bindings into positive, nonrecursive rule alternatives."
  (:require [datalevin.parser :as p]
            [datalevin.jolt.query.interaction :as interaction]
            [datalevin.jolt.query.interaction-score :as score]))

(defn- simple-head? [head]
  (and (every? #(and (symbol? %) (.startsWith (name %) "?")) head)
       (apply distinct? head)))

(defn- bodies [branches]
  (when (and (> (count branches) 1)
             (every? (fn [[[_ & head] & body]]
                       (and (simple-head? head)
                            (every? (fn [form]
                                      (let [node (p/parse-clause form)]
                                        (or (instance? datalevin.parser.Pattern node)
                                            (instance? datalevin.parser.Predicate node)
                                            (instance? datalevin.parser.Function node)))) body)))
                     branches))
    (mapv (fn [[[_ & head] & body]] {:head (vec head) :where (vec body)}) branches)))

(defn- specialize-call [clause bound program]
  (let [terms (:terms clause)
        anchored (into [] (keep-indexed (fn [i [kind x]]
                                          (when (or (= kind :constant) (and (= kind :var) (bound x))) i)))
                       terms)]
    (when (and (seq anchored) (every? #(= (count terms) (count (:head %))) program))
      (assoc clause :kind :expression :bound-rule program
             :positions anchored :plans (atom nil)
             :interaction (interaction/compile-program program anchored)
             :vars (into #{} (keep (fn [i] (let [[kind x] (terms i)] (when (= :var kind) x)))) anchored)
             :bindings (into #{} (keep (fn [[kind x]] (when (= kind :var) x))) terms)))))

(defn specialize [clauses inputs rules]
  (if (and (seq rules) (some #(= :rule (:kind %)) clauses))
    (let [program (into {} (keep (fn [[name bs]] (when-let [program (bodies bs)] [name program])))
                        (group-by ffirst rules))]
      (if (seq program)
        (second
         (reduce (fn [[bound out] c]
                   (let [clause (or (when (and (= :rule (:kind c)) (program (:name c)))
                                      (specialize-call c bound (program (:name c)))) c)
                         vars (concat (:bindings clause) (when (:binding clause) [(:binding clause)])
                                      (keep (fn [[kind x]] (when (= :var kind) x)) (:terms clause)))]
                     [(into bound vars) (conj out clause)]))
                 [inputs []] clauses))
        clauses))
    clauses))

(defn rows [clause row prepare execute match-row probe restricted]
  (let [{:keys [terms positions bound-rule plans interaction]} clause
        values (mapv (fn [i] (let [[kind x] (terms i)] (if (= kind :var) (get row x) x))) positions)
        tuples (or (when (and interaction (every? some? values))
                     (interaction/execute interaction positions values probe restricted))
                   (let [templates (or @plans
                                       (reset! plans
                                         (mapv (fn [{:keys [head where]}]
                                                 (prepare {:find head :in (into '[$] (map head positions))
                                                           :where where}))
                                               bound-rule)))]
                     (mapcat #(execute % values) templates)))]
    (into #{} (keep #(match-row row terms %)) tuples)))

(defn- score-plan [clause]
  (when (= 'or-join (:logical clause))
    (let [plans (:plans clause)
          cached (get @plans ::score ::unplanned)]
      (if (= cached ::unplanned)
        (let [plan (score/compile-plan clause)]
          (swap! plans assoc ::score plan)
          plan)
        cached))))

(defn defer-scoring? [clause row patterns]
  (when (seq patterns)
    (when-let [{:keys [amount member]} (score-plan clause)]
      (let [produced #{amount member}]
        (some
          (fn [{:keys [kind terms]}]
            (let [[tag entity] (first terms)]
              (and (= :pattern kind)
                   (or (= :constant tag) (and (= :var tag) (contains? row entity)))
                   (not-any? (fn [[type value]] (and (= :var type) (produced value))) terms))))
          patterns)))))

(defn score-rows [clause row probe restricted scalars]
  (when-let [plan (score-plan clause)]
    (when (and (not (contains? restricted (:creator plan)))
               (not-any? #(contains? scalars %) (:locals plan)))
      (score/execute plan row probe))))
