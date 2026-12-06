(ns datalevin.jolt.query.bound-rules
  "Push correlated head bindings into positive, nonrecursive rule alternatives."
  (:require [datalevin.parser :as p]))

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

(defn rows [clause row prepare execute match-row]
  (let [{:keys [terms positions bound-rule plans]} clause
        templates (or @plans
                      (reset! plans
                        (mapv (fn [{:keys [head where]}]
                                (prepare {:find head :in (into '[$] (map head positions)) :where where}))
                              bound-rule)))
        values (mapv (fn [i] (let [[kind x] (terms i)] (if (= kind :var) (get row x) x))) positions)]
    (into #{} (comp (mapcat #(execute % values)) (keep #(match-row row terms %))) templates)))
