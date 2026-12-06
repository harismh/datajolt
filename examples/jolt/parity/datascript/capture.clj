(def write-at-close? false)
(def write-signature (atom nil))

(defn retract-order [ids]
  (if-let [path (System/getenv "DS_RETRACT_ORDER")]
    (let [order (edn/read-string (slurp path))]
      (assert (= (count order) (count ids) (count (set ids))))
      (assert (= (set ids) (set order)))
      order)
    (shuffle ids)))

(defn record-write! [db]
  (let [triples (mapv (fn [fact] [(:e fact) (:a fact) (:v fact)]) (d/datoms db :eav))]
    (reset! write-signature (vec (sort triples)))
    db))

(defn record-close! [db]
  (when write-at-close? (record-write! db))
  (d/close-db db))

(defn record-answer! [label kind result]
  (let [answer (if (= kind :write) @write-signature (vec (sort result)))]
    (when (nil? answer) (throw (ex-info "Missing case result" {:case label})))
    (spit (System/getenv "DS_ANSWER") (pr-str answer))
    (println "DATASCRIPT-CASE-PASSED" label)))
