(ns datalevin.jolt.query.ordered-join
  "Find an independently anchored domain joined to an ordered entity scan."
  (:require [clojure.set :as set]))

(defn- clause-variables [{:keys [terms vars bindings binding]}]
  (into (cond-> (into (or vars #{}) bindings) binding (conj binding))
        (keep (fn [[kind value]] (when (= :var kind) value)))
        terms))

(defn- component [clauses variable]
  (loop [known #{variable}]
    (let [expanded (reduce (fn [variables [_ _ clause-vars]]
                             (if (some variables clause-vars)
                               (into variables clause-vars)
                               variables))
                           known clauses)]
      (if (= known expanded) known (recur expanded)))))

(defn- domain-clause? [{:keys [kind logical branches]}]
  (or (= kind :pattern)
      (and (#{'or 'or-join} logical) (every? :deterministic? branches))))

(defn- anchored? [row {:keys [kind terms]}]
  (let [bound? (fn [[kind value]]
                 (some? (case kind :var (get row value) :constant value nil)))
        [entity [_ attribute] value] terms]
    (and (= kind :pattern) (or (bound? entity) (and (keyword? attribute) (bound? value))))))

(defn plan [clauses row driving-index]
  (let [[[kind entity :as entity-term] _ [_ ordered]] (:terms (nth clauses driving-index))
        inputs (set (keys row))]
    (when (and (= :var kind) (not (contains? inputs entity)) (not= entity ordered))
      (let [indexed (into []
                          (keep-indexed
                            (fn [index clause]
                              (when (not= index driving-index)
                                [index clause (set/difference (clause-variables clause) inputs)])))
                          clauses)]
        (some
          (fn [[index {:keys [kind terms]}]]
            (let [[from [attribute-kind attribute] [target-kind target]] terms]
              (when (and (= kind :pattern) (= from entity-term)
                         (= :constant attribute-kind) (keyword? attribute)
                         (= :var target-kind) (not (contains? inputs target))
                         (distinct? entity ordered target))
                (let [others (filterv #(not= (first %) index) indexed)
                      variables (component others target)
                      domain (into [] (filter (fn [[_ _ vars]] (some variables vars))) others)]
                  (when (and (not (contains? variables entity))
                             (not (contains? variables ordered))
                             (every? (comp domain-clause? second) domain)
                             (some #(anchored? row (second %)) domain))
                    {:connector-index index :attribute attribute :variable target
                     :domain-indexes (into #{} (map first) domain)})))))
          indexed)))))
