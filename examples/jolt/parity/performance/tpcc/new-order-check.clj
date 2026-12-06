(require '[clojure.edn :as edn])
(let [[a b] (map #(edn/read-string (slurp %)) *command-line-args*)]
  (assert (= (mapv #(select-keys % [:trace? :input :result]) a)
             (mapv #(select-keys % [:trace? :input :result]) b)))
  (doseq [[name rows] [[:jolt a] [:jvm b]]]
    (let [traced (filter :trace? rows)
          events (apply merge-with (fn [[n a] [m b]] [(+ n m) (+ a b)]) (map :events traced))
          wire (into {} (keep (fn [[tag [n _]]] (when (vector? tag) [(second tag) n]))) events)]
      (prn {:engine name :traced (count traced) :traced-ms (reduce + (map :ms traced))
            :public-count-and-ms (dissoc (into {} (filter (fn [[k _]] (keyword? k))) events) nil)
            :outbound-requests wire :total-outbound-requests (reduce + (vals wire))
            :lines (mapv (comp count :ol :input) rows)
            :status (mapv (comp :status :result) rows)})))
  (prn :exact-new-order-results (count a)))
