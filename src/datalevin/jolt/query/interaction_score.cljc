(ns datalevin.jolt.query.interaction-score
  "Compute anchored contributions with a single existential tag witness.")

(defn- pattern? [form]
  (and (vector? form) (= 3 (count form)) (keyword? (second form))))

(defn- ground [form]
  (when (and (vector? form) (= 2 (count form)) (symbol? (second form)))
    (let [call (first form)]
      (when (and (seq? call) (= 2 (count call)) (= 'ground (first call))
                 (or (number? (second call)) (keyword? (second call))))
        [(second form) (second call)]))))

(defn- body [form]
  (if (and (seq? form) (= 'and (first form))) (vec (rest form)) [form]))

(defn- role [entity forms]
  (first (filter #(and (pattern? %) (= entity (first %))) forms)))

(defn- minimum-witness [form member peer post-attr interest-attr tag]
  (when (and (seq? form) (= 'not-join (first form)) (= 5 (count form))
             (= #{member peer tag} (set (second form))))
    (let [clauses (drop 2 form)
          [_ _ smaller] (role member clauses)]
      (when (and (symbol? smaller)
                 (not (#{member peer tag '_} smaller))
                 (= (set clauses) #{[member post-attr smaller]
                                   [peer interest-attr smaller]
                                   [(list '< smaller tag)]}))
        smaller))))

(defn- member-plan [form member start amount]
  (when (and (seq? form) (= 'or-join (first form)) (= 4 (count form))
             (= #{member start amount} (set (second form))))
    (let [alternatives (mapv body (drop 2 form))
          default (some #(when (= 1 (count %)) (ground (first %))) alternatives)
          witness (first (filter #(= 4 (count %)) alternatives))
          bonus (some ground witness)
          [entry-var tag-attr tag] (role member witness)
          [start-var interest-attr interest] (role start witness)
          neg (first (filter seq? witness))
          smaller (minimum-witness neg member start tag-attr interest-attr tag)]
      (when (and (= amount (first default) (first bonus))
                 (every? number? [(second default) (second bonus)])
                 (= member entry-var) (= start start-var) (symbol? tag) (not (#{member start amount '_} tag))
                 (= interest tag)
                 smaller)
        {:default (second default) :bonus (second bonus)
         :tag-attr tag-attr :interest-attr interest-attr
         :locals #{tag smaller}}))))

(defn compile-plan [{:keys [logical exposed branches]}]
  (when (and (= 'or-join logical) (= 4 (count exposed)) (= 2 (count branches)))
    (let [where (mapv :where branches)
          base (first (filter #(= 2 (count %)) where))
          main (first (filter #(= 3 (count %)) where))
          grounds (keep ground base)
          [member zero-key] (first (filter (comp keyword? second) grounds))
          [amount zero] (first (filter (comp number? second) grounds))]
      (when (and member amount (not= member amount))
        (let [patterns (filterv pattern? main)
              [anchor] (filter (fn [[e _ v]] (and (= member e) (not= '_ v))) patterns)
              [guard] (filter (fn [[e _ v]] (and (= member e) (= '_ v))) patterns)
              person (nth anchor 2 nil)
              start (first (remove #{member amount person} exposed))]
          (when (and (= 2 (count patterns)) anchor guard
                     (every? exposed [member amount person start])
                     (= 4 (count (set [member amount person start]))))
            (when-let [score (member-plan (first (filter seq? main)) member start amount)]
              (merge score {:person person :start start :member member :amount amount
                            :creator (second anchor) :guard (second guard)
                            :zero-key zero-key :zero zero}))))))))

(defn- contribute [rows row member amount e value]
  (if (and (or (not (contains? row member)) (= (row member) e))
           (or (not (contains? row amount)) (= (row amount) value)))
    (conj rows (assoc row member e amount value))
    rows))

(defn execute [{:keys [person start member amount creator guard zero-key zero
                       interest-attr tag-attr default bonus]} row probe]
  (when (and (some? (row person)) (some? (row start)))
    (let [interests (into #{} (map #(nth % 2)) (probe (row start) interest-attr nil))]
      (when (every? number? interests)
        (reduce
          (fn [rows [e]]
            (if (first (probe e guard nil))
              (let [tags (when (seq interests) (mapv #(nth % 2) (probe e tag-attr nil)))]
                (if (every? number? tags)
                  (cond-> (contribute rows row member amount e default)
                    (some #(contains? interests %) tags)
                    (contribute row member amount e bonus))
                  (reduced nil)))
              rows))
          (contribute #{} row member amount zero-key zero)
          (probe nil creator (row person)))))))
