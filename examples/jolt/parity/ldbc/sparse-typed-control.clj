(require '[clojure.edn :as edn] '[datalevin.core :as d])

(def controls
  [[:place/id 0] [:tag/id 0] [:person/id 14] [:forum/id 0]
   [:message/id 1236950581248] [:message/id 2336462209025]])

(defn capture [path lookups]
  (let [conn (d/get-conn path)]
    (try
      (let [db (d/db conn)]
        (mapv (fn [lookup]
                (let [e (d/entid db lookup)
                      rows (when e (mapv (juxt :e :a :v) (d/datoms db :eav e)))]
                  (assert (seq rows))
                  {:lookup lookup :entity e :facts (set rows)}))
              lookups))
      (finally (d/close conn)))))

(let [[path target reference scope] *command-line-args*
      controls (if (= "partial" scope) (take 4 controls) controls)
      compare? (and reference (not= "-" reference))
      rows (if compare?
             (with-redefs-fn
               {(ns-resolve 'datalevin.core 'read-entities)
                (fn [& _] (throw (ex-info "Selective read enumerated the whole entity store" {})))}
               #(capture path controls))
             (capture path controls))]
  (if compare?
    (let [expected (edn/read-string (slurp reference))]
      (assert (= (vec (take (count rows) expected)) rows))
      (prn :sparse-typed-rows-verified (count rows) (reduce + (map #(count (:facts %)) rows))))
    (prn :pinned-jvm-typed-rows (count rows)))
  (spit target (str (pr-str rows) "\n")))
