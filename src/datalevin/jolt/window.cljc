(ns datalevin.jolt.window
  "Sort distinct result tuples and apply the parsed query window before collection projection."
  (:require [datalevin.parser :as p]))

(defn- bound [inputs value positive?]
  (if (symbol? value)
    (let [x (get inputs value)]
      (when-not (and (contains? inputs value) (integer? x) (if positive? (pos? x) (<= 0 x)))
        (throw (ex-info "Invalid scalar input for query window" {:variable value :value x})))
      x)
    value))

(defn order-comparator [{:keys [qfind qorder]}]
  (when (seq qorder)
    (let [columns (mapv (fn [el]
                        (cond (p/aggregate? el) (:symbol (last (:args el)))
                              (p/pull? el) (get-in el [:variable :symbol])
                              :else (:symbol el)))
                        (p/find-elements qfind))
          keys (mapv (fn [[key direction]]
                       [(if (integer? key) key (.indexOf columns key)) direction])
                     (partition 2 qorder))]
      (fn [left right]
        (loop [remaining (seq keys)]
          (if-let [[idx dir] (first remaining)]
            (let [a (nth left idx) b (nth right idx)
                  c (if (= dir :asc) (compare a b) (compare b a))]
              (if (zero? c) (recur (next remaining)) c))
            0))))))

(defn prepare [{:keys [qlimit qoffset] :as parsed} inputs]
  (let [limit (bound inputs qlimit true)
        offset (bound inputs qoffset false)
        comparator (order-comparator parsed)]
    (when (or comparator (some? limit) (some? offset))
      (fn [rows]
        (let [ordered (if (and (seq rows) comparator)
                        (sort comparator rows)
                        rows)]
          (if (or (and limit (not= -1 limit)) (and offset (pos? offset)))
            (let [window (drop (or offset 0) ordered)]
              (vec (if (and limit (not= -1 limit)) (take limit window) window)))
            ordered))))))
