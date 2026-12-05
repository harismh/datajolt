(ns datalevin.jolt.transaction
  "Pure transaction rules for the embedded Jolt store."
  (:require [clojure.edn :as edn]))

(defn- invalid [message form] (throw (ex-info message {:form form})))

(defn- edn-keyword? [x]
  ;; Programmatic keywords can contain whitespace and reader delimiters. A
  ;; printed keyword which reads as a different value cannot be persisted as EDN.
  (and (keyword? x)
       (try (= x (edn/read-string (str x))) (catch Exception _ false))))

(defn check-schema [schema]
  (when-not (map? schema) (invalid "Expected an attribute schema map" schema))
  (doseq [[attr spec] schema]
    (when-not (and (edn-keyword? attr) (not= "db" (namespace attr)) (map? spec)
                   (every? #{:db/valueType :db/cardinality} (keys spec))
                   (#{:db.type/string :db.type/boolean :db.type/keyword
                      :db.type/long :db.type/ref} (:db/valueType spec))
                   (#{:db.cardinality/one :db.cardinality/many}
                     (:db/cardinality spec :db.cardinality/one)))
      (invalid "Unsupported attribute schema" [attr spec])))
  schema)

(defn many? [schema attr] (= :db.cardinality/many (get-in schema [attr :db/cardinality])))

(defn- operations [schema tx-data]
  (when-not (sequential? tx-data) (invalid "Expected sequential transaction data" tx-data))
  (mapcat (fn [form]
            (cond
              (map? form)
              (let [e (:db/id form)]
                (when-not e (invalid "An entity map requires :db/id" form))
                (for [[a value] (dissoc form :db/id)
                      v (if (and (many? schema a) (coll? value)) value [value])]
                  [:db/add e a v]))
              (and (vector? form) (= 4 (count form)) (#{:db/add :db/retract} (first form)))
              [form]
              :else (invalid "Unsupported transaction form" form)))
          tx-data))

(defn- eid? [x] (and (integer? x) (<= 1 x Long/MAX_VALUE)))
(defn- value? [type v]
  (case type
    :db.type/string (string? v)
    :db.type/boolean (boolean? v)
    :db.type/keyword (edn-keyword? v)
    :db.type/long (and (integer? v) (<= Long/MIN_VALUE v Long/MAX_VALUE))
    :db.type/ref (eid? v)
    false))

(defn- resolve-id [tempids id]
  (or (get tempids id) (when (eid? id) id)
      (invalid "Expected a positive entity id or a negative integer tempid" id)))

(defn- change [schema tempids state [op raw-e a raw-v :as form]]
  (let [e (resolve-id tempids raw-e)
        type (:db/valueType (get schema a))
        v (if (= type :db.type/ref) (resolve-id tempids raw-v) raw-v)
        _ (when-not (value? type v) (invalid "Unknown attribute or invalid value" form))
        old (get-in state [:entities e a] #{})
        new (case op :db/retract (disj old v) :db/add (if (many? schema a) (conj old v) #{v}))]
    (if (= old new) state
        (let [attrs (get-in state [:entities e] {})
              attrs (if (seq new) (assoc attrs a new) (dissoc attrs a))]
          (-> state
              (update :entities #(if (seq attrs) (assoc % e attrs) (dissoc % e)))
              (update :changed conj e)
              (update :tx-data into
                      (concat (for [x old :when (not (contains? new x))]
                                {:e e :a a :v x :added false})
                              (for [x new :when (not (contains? old x))]
                                {:e e :a a :v x :added true}))))))))

(defn apply-tx [schema entities high-id tx-data]
  (let [ops (vec (operations schema tx-data))
        ids (mapcat (fn [[_ e a v]] (if (= :db.type/ref (get-in schema [a :db/valueType]))
                                      [e v] [e])) ops)
        max-id (reduce max high-id (filter eid? ids))
        negatives (distinct (filter #(and (integer? %) (neg? %)) ids))
        tempids (zipmap negatives (map + (repeat max-id) (range 1 (inc (count negatives)))))
        high (+ max-id (count negatives))]
    (when (> high Long/MAX_VALUE) (invalid "Entity id space exhausted" high))
    (let [result (reduce (partial change schema tempids)
                         {:entities entities :changed #{} :tx-data []} ops)]
      (doseq [id (vals tempids)]
        (when-not (contains? (:entities result) id)
          (invalid "Unresolved temporary entity" id)))
      (assoc result :tempids tempids :high-id high))))
