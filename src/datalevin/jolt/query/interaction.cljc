(ns datalevin.jolt.query.interaction
  "Bound two-endpoint joins with existential edge classification.")

(defn- literal-pattern? [form]
  (and (vector? form) (= 3 (count form)) (keyword? (second form))))

(defn- variable? [sym]
  (and (symbol? sym) (.startsWith (name sym) "?")))

(defn- ground-value [form target]
  (when (and (vector? form) (= 2 (count form)) (= (second form) target))
    (let [call (first form)]
      (when (and (seq? call) (= 2 (count call)) (= 'ground (first call)) (number? (second call)))
        (second call)))))

(defn- edge-branch [{:keys [where head]} positions]
  (when (and (= 4 (count head)) (= 5 (count where)) (= 2 (count positions)))
    (let [endpoints (mapv head positions)
          outputs (vec (remove (set endpoints) head))
          weight (some #(ground-value % (second outputs)) where)
          edge (first outputs)
          patterns (filterv literal-pattern? where)]
      ;; The two endpoint anchors may occur in either textual order.
      (when (and (= 4 (count patterns)) (some? weight))
        (some
          (fn [[e anchor bound-source]]
            (when (and (= e edge) (some #{bound-source} endpoints))
              (let [bound-target (first (remove #{bound-source} endpoints))]
                (some
                  (fn [[link-entity relation parent]]
                    (when (and (= edge link-entity) (variable? parent)
                               (not (some #{parent} head))
                               (not= anchor relation)
                               (some #{[parent anchor bound-target]} patterns))
                      (when-let [[_ guard _]
                                 (first (filter (fn [[entity _ value]]
                                                  (and (= parent entity) (= '_ value)))
                                                patterns))]
                        {:anchor anchor :relation relation :guard guard :weight weight
                         :source (.indexOf endpoints bound-source)
                         :target (.indexOf endpoints bound-target)
                         :edge-position (.indexOf head edge)
                         :weight-position (.indexOf head (second outputs))})))
                  patterns))))
          patterns)))))

(defn compile-program [branches positions]
  (let [plans (mapv #(edge-branch % positions) branches)]
    (when (and (seq plans) (every? some? plans))
      (group-by #(select-keys % [:anchor :relation :source :target :edge-position :weight-position]) plans))))

(def ^:private posting-cap 65536)

(defn- postings [probe anchor value]
  (reduce (fn [entities [e]]
            (if (>= (count entities) posting-cap)
              (reduced nil)
              (conj entities e)))
          #{} (probe nil anchor value)))

(defn- classify [probe classifiers parent]
  (reduce (fn [out {:keys [guard weight]}]
            (if (first (probe parent guard nil)) (conj out weight) out))
          [] classifiers))

(defn- directed [out probe sources targets relation reverse? emit classify-parent]
  (cond
    (or (empty? sources) (empty? targets)) out

    (or (not reverse?) (<= (count sources) (count targets)))
    (reduce
      (fn [out edge]
        (reduce
          (fn [out [_ _ parent]]
            (if (contains? targets parent)
              (reduce (fn [out weight] (emit out edge weight)) out (classify-parent parent))
              out))
          out (probe edge relation nil)))
      out sources)

    :else
    (reduce
      (fn [out parent]
        (let [weights (classify-parent parent)]
          (if (seq weights)
            (reduce (fn [out [edge]]
                      (if (contains? sources edge)
                        (reduce (fn [out weight] (emit out edge weight)) out weights)
                        out))
                    out (probe nil relation parent))
            out)))
      out targets)))

(defn execute [program positions values probe restricted]
  ;; Build one endpoint posting even when there are several classifications.
  (let [anchors (into #{} (map :anchor) (keys program))]
    (when-not (some restricted anchors)
      (let [domains (into {} (for [anchor anchors, pos (range 2)]
                               [[anchor pos] (postings probe anchor (values pos))]))]
        (when (every? some? (vals domains))
          (let [head (reduce (fn [row [idx value]] (assoc row idx value)) [nil nil nil nil]
                             (map vector positions values))]
            (reduce-kv
              (fn [out {:keys [anchor relation source target edge-position weight-position]} classifiers]
                (let [emit (fn [out edge weight]
                             (conj out (assoc head edge-position edge weight-position weight)))
                      classify-parent (partial classify probe classifiers)]
                  (directed out probe (get domains [anchor source]) (get domains [anchor target])
                            relation (not (contains? restricted relation)) emit classify-parent)))
              #{} program)))))))
