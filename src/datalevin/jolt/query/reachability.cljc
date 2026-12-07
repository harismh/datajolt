(ns datalevin.jolt.query.reachability
  "Traverse a reflexive transitive binary rule from its bound endpoint.")

(defn- query-variable? [v]
  (and (symbol? v) (.startsWith (name v) "?")))

(defn- reflexive-shape [branches]
  (when (= 3 (count branches))
    (let [edge (some (fn [[[rel a b] & body]]
                       (let [[pattern] body
                             [e attr v] (when (vector? pattern) pattern)]
                         (when (and (= 1 (count body)) (= 3 (count pattern)) (keyword? attr)
                                    (every? query-variable? [a b]) (not= a b)
                                    (= #{a b} (set [e v])))
                           {:attr attr :forward? (= e a) :name rel}))) branches)]
      (when edge
        (let [{:keys [attr forward? name]} edge
              identity? (some (fn [[[_ a b] & body]]
                                (or (= body (list [(list 'ground a) b]))
                                    (= body (list [(list 'ground b) a])))) branches)
              step? (some (fn [[[_ a b] & body]]
                            (let [invocation (first (filter seq? body))
                                  pattern (first (filter vector? body))
                                  [e edge-attr v] pattern
                                  [from to] (if forward? [e v] [v e])
                                  [r x y] invocation]
                              (and (= 2 (count body)) (= attr edge-attr) (= r name)
                                   (= 3 (count invocation)) (= 3 (count pattern))
                                   (or (and (= x a) (= y from) (= to b) (not (#{a b} y)) (query-variable? y))
                                       (and (= y b) (= x to) (= from a) (not (#{a b} x)) (query-variable? x))))))
                          branches)]
          (when (and identity? step?) edge))))))

(defn- terminal-shape [branches]
  (when (= 2 (count branches))
    (let [base (some (fn [[[_ a b] & body]]
                       (when (and (= 2 (count body)) (every? query-variable? [a b]) (not= a b)
                                  (some #{[(list 'ground a) b]} body))
                         (some (fn [pattern]
                                 (when (and (vector? pattern) (= 3 (count pattern)))
                                   (let [[e attr value] pattern]
                                     (when (and (= e a) (keyword? attr)
                                                (or (= value '_) (and (some? value) (not (symbol? value)))))
                                       [attr (when-not (= value '_) value)])))) body))) branches)]
      (when base
        (some (fn [[[r a b] & body]]
                (let [[called via dest :as invocation] (first (filter seq? body))
                      [e attr v :as edge] (first (filter vector? body))]
                  (when (and (= 2 (count body)) (= 3 (count edge)) (= 3 (count invocation))
                             (keyword? attr) (= r called) (= dest b) (every? query-variable? [a via b])
                             (distinct? a via b) (= #{e v} #{a via}))
                    {:attr attr :forward? (= e a) :terminal base}))) branches)))))

(defn- marked? [probe [attribute value] entity]
  (boolean (reduce (fn [_ _] (reduced true)) false (probe entity attribute value))))

(defn- endpoints [probe attr forward? start]
  (loop [seen #{start} queue [start] index 0]
    (if (= index (count queue))
      seen
      (let [v (nth queue index)
            facts (if forward? (probe v attr nil) (probe nil attr v))
            new (into #{} (comp (map #(nth % (if forward? 2 0))) (remove seen)) facts)]
        (recur (into seen new) (into queue new) (inc index))))))

(defn- known? [bound [kind x]]
  (or (= kind :constant) (and (= kind :var) (contains? bound x))))

(defn- term-value [row [kind value]]
  (if (= kind :var) (get row value) value))

(defn- attach [clause bound {:keys [attr forward? terminal]}]
  (let [[left right] (:terms clause)
        left? (known? bound left)
        anchor (if left? left right)
        opposite (if left? right left)
        vars (into #{} (keep #(when (= :var (first %)) (second %))) (:terms clause))
        cache (volatile! {})]
    (when (and (= 2 (count (:terms clause))) (known? bound anchor))
      (assoc clause :kind :expression :vars (if (= :var (first anchor)) #{(second anchor)} #{})
             :bindings vars
             :reach (fn [probe row]
                      (let [v (term-value row anchor)
                            found (or (get @cache v)
                                      (let [all (if (or left? (nil? terminal) (marked? probe terminal v))
                                                  (endpoints probe attr (if left? forward? (not forward?)) v)
                                                  #{})
                                            valid (if (and left? terminal)
                                                    (into #{} (filter #(marked? probe terminal %)) all) all)]
                                        (when (<= (count valid) 2048)
                                          (when (= (count @cache) 64) (vreset! cache {}))
                                          (vswap! cache assoc v valid))
                                        valid))
                            tuple (fn [other] (if left? [v other] [other v]))]
                        (if (known? row opposite)
                          (let [wanted (term-value row opposite)]
                            (when (contains? found wanted) [(tuple wanted)]))
                          (map tuple found))))))))

(defn specialize [clauses inputs rules]
  (if (and (seq rules) (some #(= :rule (:kind %)) clauses))
    (let [shapes (into {} (keep (fn [[r bs]] (when-let [s (or (reflexive-shape bs) (terminal-shape bs))] [r s])))
                       (group-by ffirst rules))]
      (if (seq shapes)
        (second
          (reduce (fn [[bound out] clause]
                    (let [c (or (when-let [s (and (= :rule (:kind clause)) (shapes (:name clause)))]
                                  (attach clause bound s)) clause)
                          more (concat (keep #(when (= :var (first %)) (second %)) (:terms c))
                                       (:bindings c) (when (:binding c) [(:binding c)]))]
                      [(into bound more) (conj out c)])) [inputs []] clauses))
        clauses))
    clauses))
