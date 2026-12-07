(ns datalevin.jolt.query.posting-bridge
  "Join two bound AVE lookups through values of their respective entities.")

(defn plans [patterns]
  (let [legs (for [{[entity [a-key a] anchor] :terms :as left} patterns
                   {[target [b-key b] common] :terms :as right} patterns
                   :when (and (= :pattern (:kind left) (:kind right))
                              (= :var (first entity) (first common))
                              (= :constant a-key b-key)
                              (keyword? a) (keyword? b) (not= a b)
                              (= target entity) (not= entity common)
                              (not= anchor common) (not= anchor entity)
                              (#{:var :constant} (first anchor)))]
               {:entity (second entity) :group (second common) :anchor anchor
                :a a :b b :clauses [left right]})]
    (vec (for [[left & later] (take-while seq (iterate next (seq legs)))
               right later
               :when (and (= (:anchor left) (:anchor right)) (= (:group left) (:group right))
                          (not= (:entity left) (:entity right)))]
           {:left left :right right :clauses (set (concat (:clauses left) (:clauses right)))}))))

(defn candidates [plans reader row patterns]
  (when (seq plans)
    (some (fn [{:keys [left right clauses]}]
            (let [[kind key] (:anchor left)
                  value (if (= kind :constant) key (get row key))
                  vars [(:entity left) (:entity right) (:group left)]]
              (when (and (some? value) (not-any? #(contains? row %) vars)
                         (every? (set patterns) clauses))
                (when-some [tuples (reader (:a left) (:b left) (:a right) (:b right) value)]
                  [vars tuples (filterv (complement clauses) patterns)]))))
          plans)))
