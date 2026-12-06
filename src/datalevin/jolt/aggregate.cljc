(ns datalevin.jolt.aggregate
  "Group distinct find/with tuples before evaluating aggregate columns."
  (:require [datalevin.parser :as p]))

(defn- extremum [prefer? values]
  (reduce (fn [best x] (if (prefer? (compare x best) 0) x best)) (first values) (next values)))

(def ^:private functions
  {'count count
   'count-distinct (comp count set)
   'sum #(reduce + 0 %)
   'avg #(/ (double (reduce + 0 %)) (count %))
   'max #(extremum > %)
   'min #(extremum < %)
   'distinct set
   'datalevin-bench.core/sql-min
   (fn [values]
     (when-let [present (seq (remove #{:datalevin-bench.core/sql-null} values))]
       (extremum < present)))})

(defn- column [el]
  (cond
    (instance? datalevin.parser.Variable el) [(:symbol el) nil]
    (p/aggregate? el)
    (let [f (get functions (:symbol (:fn el)))
          [x & extra] (:args el)]
      (when-not (and f (nil? extra) (instance? datalevin.parser.Variable x))
        (throw (ex-info "Unsupported Jolt aggregate projection" {:element el})))
      [(:symbol x) f])
    :else (throw (ex-info "Unsupported Jolt projection" {:element el}))))

(defn prepare [find-elements with-vars]
  (let [columns (mapv column find-elements)
        basis (vec (distinct (concat (map first columns) with-vars)))
        indexes (zipmap basis (range (count basis)))
        slots (mapv (fn [[v f]] [(indexes v) f]) columns)
        group-indices (mapv first (remove second slots))
        aggregate? (some second slots)]
    {:collect (fn [seen row] (conj seen (mapv row basis)))
     :finish (fn [seen]
               (if aggregate?
                 (mapv (fn [[_ tuples]]
                         (mapv (fn [[i f]]
                                 (if f (f (map #(nth % i) tuples)) (nth (first tuples) i))) slots))
                       (group-by (fn [tuple] (mapv tuple group-indices)) seen))
                 (mapv (fn [tuple] (mapv (fn [[i _]] (nth tuple i)) slots)) seen)))}))
