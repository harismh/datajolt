(ns datalevin.jolt.transaction
  "Pure transaction rules for the embedded Jolt store.

  Unique identity is supported on cardinality-one attributes. Lookup refs in
  :db/id resolve in the pre-transaction database; ref-valued lookup refs may
  also resolve identity values added earlier in the same transaction. Tempid
  forward refs still resolve within a transaction. :db.unique/value and
  forward lookup refs to future transaction forms are unsupported. Conflicting
  identities or explicit EIDs fail the whole transaction."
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
                   (every? #{:db/valueType :db/cardinality :db/unique} (keys spec))
                   (#{:db.type/string :db.type/boolean :db.type/keyword
                      :db.type/long :db.type/ref} (:db/valueType spec))
                   (#{:db.cardinality/one :db.cardinality/many}
                     (:db/cardinality spec :db.cardinality/one))
                   (or (nil? (:db/unique spec))
                       (and (= :db.unique/identity (:db/unique spec))
                            (not= :db.cardinality/many (:db/cardinality spec)))))
      (invalid "Unsupported attribute schema" [attr spec])))
  schema)

(defn many? [schema attr] (= :db.cardinality/many (get-in schema [attr :db/cardinality])))

(defn- lookup-ref? [x]
  (and (vector? x) (= 2 (count x)) (keyword? (first x))))

(defn- operations [tx-data]
  (when-not (sequential? tx-data) (invalid "Expected sequential transaction data" tx-data))
  (mapv (fn [form]
          (cond
            (map? form) [:db/map form]
            (and (vector? form) (= 4 (count form)) (#{:db/add :db/retract} (first form))) form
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

(defn- resolve-id [tempids lookup-refs id]
  (or (get tempids id) (get lookup-refs id) (when (eid? id) id)
      (invalid "Expected a positive entity id or a negative integer tempid" id)))

(defn- identity-attrs [schema]
  (into #{} (keep (fn [[a spec]] (when (= :db.unique/identity (:db/unique spec)) a))) schema))

(defn- identity-index [schema entities]
  (let [unique (identity-attrs schema)]
    (if (empty? unique)
      {}
      (reduce-kv (fn [index e attrs]
                   (reduce-kv (fn [index a values]
                                (if (contains? unique a)
                                  (reduce (fn [index value]
                                            (assoc index [a value] e)) index values)
                                  index))
                              index attrs))
                 {} entities))))

(defn- resolve-lookup [index schema lookup]
  (let [attr (first lookup)]
    (when-not (= :db.unique/identity (get-in schema [attr :db/unique]))
      (invalid "Lookup ref attribute is not unique identity" lookup))
    (or (get index lookup)
        (invalid "Nothing found for entity id" lookup))))

(defn- identity-pairs [schema entity]
  (for [[a value] (dissoc entity :db/id)
        :when (= :db.unique/identity (get-in schema [a :db/unique]))]
    [a value]))

(defn- prepare-maps [schema existing-index map-forms]
  (loop [remaining map-forms, owners existing-index, aliases {}, prepared []]
    (if-let [entity (first remaining)]
      (let [raw-id (:db/id entity)
            lookup-id (when (lookup-ref? raw-id) (resolve-lookup existing-index schema raw-id))
            raw-target (or lookup-id raw-id)
            pairs (vec (identity-pairs schema entity))
            matched (into #{} (keep #(get owners %)) pairs)
            _ (when (> (count matched) 1)
                (invalid "Conflicting upsert: identity attributes resolve to different entities"
                         pairs))
            matched-id (first matched)
            target (or matched-id raw-target)
            _ (when (and matched-id (eid? raw-target) (not= matched-id raw-target))
                (invalid (str "Conflicting upsert: identity resolves to " matched-id
                              ", but entity already has :db/id " raw-target)
                         entity))
            _ (when-not (or (eid? target) (and (integer? target) (neg? target)))
                (invalid "An entity map requires :db/id or a unique identity" entity))
            _ (when (and (lookup-ref? raw-id) (not= lookup-id target))
                (invalid "Conflicting upsert for lookup-ref entity id" entity))
            aliases (if (and (integer? raw-target) (neg? raw-target) matched-id
                             (not= raw-target matched-id))
                      (assoc aliases raw-target matched-id) aliases)
            owners (reduce (fn [idx pair]
                             (if-let [old (get idx pair)]
                               (if (and (integer? target) (neg? target))
                                 (assoc idx pair old)
                                 (if (= old target) idx
                                   (invalid (str "Conflicting upsert: " (pr-str pair)
                                                 " resolves to " old
                                                 ", but entity already has :db/id " target)
                                            entity)))
                               (assoc idx pair target)))
                           owners pairs)
            prepared (conj prepared [target (dissoc entity :db/id)])]
        (recur (next remaining) owners aliases prepared))
      {:aliases aliases :prepared prepared :identity-index owners})))

(defn- prepare-vector-upserts [schema owners aliases direct-ops]
  (reduce (fn [{:keys [owners aliases]} [_ raw-e attr value :as form]]
            (if (and (= :db/add (first form))
                     (= :db.unique/identity (get-in schema [attr :db/unique])))
              (let [pair [attr value]
                    target (or (get aliases raw-e) raw-e)
                    owner (get owners pair)]
                (cond
                  (and owner (not= owner target) (integer? raw-e) (neg? raw-e))
                  {:owners owners :aliases (assoc aliases raw-e owner)}

                  owner {:owners owners :aliases aliases}
                  :else {:owners (assoc owners pair target) :aliases aliases}))
              {:owners owners :aliases aliases}))
          {:owners owners :aliases aliases} direct-ops))

(defn- change [schema unique identity-lookup tempids state [op raw-e a raw-v :as form]]
  (let [e (if (lookup-ref? raw-e)
            (or (get identity-lookup raw-e) (invalid "Nothing found for entity id" raw-e))
            (resolve-id tempids identity-lookup raw-e))
        type (:db/valueType (get schema a))
        v (if (= type :db.type/ref)
            (if (lookup-ref? raw-v)
              (or (get identity-lookup raw-v)
                  (invalid "Nothing found for entity id" raw-v))
              (resolve-id tempids identity-lookup raw-v))
            raw-v)
        _ (when-not (value? type v) (invalid "Unknown attribute or invalid value" form))
        owner (when (and (= op :db/add) (contains? unique a))
                (get identity-lookup [a v]))
        _ (when (and owner (not= e owner))
            (invalid (str "Cannot add identity value " (pr-str [a v])
                          " because it belongs to entity " owner) form))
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

(defn- apply-op [schema unique tempids state form]
  (let [identity-lookup (::identity-lookup state)
        [_ raw-e attr _] form
        e (if (lookup-ref? raw-e)
            (or (get identity-lookup raw-e) (invalid "Nothing found for entity id" raw-e))
            (resolve-id tempids identity-lookup raw-e))
        old-values (get-in state [:entities e attr] #{})
        next-state (change schema unique identity-lookup tempids state form)]
    (if (contains? unique attr)
      (let [new-values (get-in next-state [:entities e attr] #{})
            lookup (reduce (fn [idx value]
                             (if (= e (get idx [attr value]))
                               (dissoc idx [attr value]) idx))
                           identity-lookup old-values)
            lookup (reduce (fn [idx value] (assoc idx [attr value] e)) lookup new-values)]
        (assoc next-state ::identity-lookup lookup))
      next-state)))

(defn apply-tx [schema entities high-id tx-data]
  (let [raw-ops (operations tx-data)
        map-count (count (filter #(and (= :db/map (first %))
                                       (not (contains? (second %) :db/id))) raw-ops))
        caller-ids (mapcat (fn [op]
                             (if (= :db/map (first op))
                               (let [entity (second op)]
                                 (concat [(:db/id entity)]
                                         (for [[a value] (dissoc entity :db/id)
                                               :when (= :db.type/ref (get-in schema [a :db/valueType]))
                                               v (if (and (many? schema a) (coll? value)
                                                          (not (lookup-ref? value))) value [value])]
                                           v)))
                               (let [[_ e a v] op]
                                 (if (= :db.type/ref (get-in schema [a :db/valueType])) [e v] [e]))))
                           raw-ops)
        caller-negatives (distinct (filter #(and (integer? %) (neg? %)) caller-ids))
        ;; Avoid collisions with caller tempids by continuing below the smallest one.
        first-implicit (dec (reduce min 0 caller-negatives))
        implicit-ids (mapv #(- first-implicit %) (range map-count))
        map-forms (loop [ops raw-ops, generated implicit-ids, out []]
                    (if-let [op (first ops)]
                      (if (= :db/map (first op))
                        (let [entity (second op)
                              implicit? (not (contains? entity :db/id))
                              entity (if implicit? (assoc entity :db/id (first generated)) entity)]
                          (recur (next ops) (if implicit? (next generated) generated)
                                 (conj out entity)))
                        (recur (next ops) generated out))
                      out))
        all-ids (concat caller-ids implicit-ids)
        negatives (distinct (filter #(and (integer? %) (neg? %)) all-ids))
        existing-index (identity-index schema entities)
        {:keys [aliases prepared identity-index]} (prepare-maps schema existing-index map-forms)
        direct-ops (vec (remove #(= :db/map (first %)) raw-ops))
        vector-upserts (prepare-vector-upserts schema identity-index aliases direct-ops)
        aliases (:aliases vector-upserts)
        resolved-positive (concat (filter eid? all-ids) (vals aliases)
                                  (map first prepared))
        max-id (reduce max high-id resolved-positive)
        unresolved (remove #(contains? aliases %) negatives)
        allocated (zipmap unresolved (map + (repeat max-id) (range 1 (inc (count unresolved)))))
        tempids (into {}
                      (map (fn [id]
                             [id (loop [target id, seen #{}]
                                  (cond
                                    (contains? seen target) (invalid "Cyclic tempid upsert" id)
                                    (contains? aliases target)
                                    (recur (get aliases target) (conj seen target))
                                    (contains? allocated target) (get allocated target)
                                    (eid? target) target
                                    :else (invalid "Unresolved tempid" id)))])
                           negatives))
        high (+ max-id (count unresolved))
        ops (loop [remaining raw-ops, prepared (seq prepared), out []]
              (if-let [op (first remaining)]
                (if (= :db/map (first op))
                  (let [[target fields] (first prepared)
                        expanded (for [[a value] fields
                                       v (if (and (many? schema a) (coll? value)
                                                  (not (and (= :db.type/ref (get-in schema [a :db/valueType]))
                                                            (lookup-ref? value)))) value [value])]
                                   [:db/add target a v])]
                    (recur (next remaining) (next prepared) (into out expanded)))
                  (recur (next remaining) prepared (conj out op)))
                out))]
    (when (> high Long/MAX_VALUE) (invalid "Entity id space exhausted" high))
    (let [unique (identity-attrs schema)
          result (reduce (partial apply-op schema unique tempids)
                         {:entities entities :changed #{} :tx-data []
                          ::identity-lookup existing-index} ops)]
      (doseq [id (vals tempids)]
        (when-not (contains? (:entities result) id)
          (invalid "Unresolved temporary entity" id)))
      (-> result
          (dissoc ::identity-lookup)
          (assoc :tempids (apply dissoc tempids (filter (set implicit-ids) (keys tempids)))
                 :high-id high)))))
