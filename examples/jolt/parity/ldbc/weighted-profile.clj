(require '[clojure.edn :as edn]
         '[datalevin.core :as d]
         '[ldbc-snb-bench.queries.interactive :as ic])

(defn stage [label f]
  (println "STAGE-START" label)
  (flush)
  (let [start (System/nanoTime)
        value (f)]
    (prn :stage label :rows (count value) :ms (/ (- (System/nanoTime) start) 1e6))
    (flush)
    value))

(defn verify-stages [path]
  (let [cases (:cases (edn/read-string (slurp "typed-jvm.edn")))
        inputs (fn [id] (:inputs (first (filter #(= id (:id %)) cases))))
        where (fn [q] (vec (take-while (complement keyword?) (rest (drop-while #(not= :where %) q)))))]
    (with-open [conn (d/get-conn path)]
      (d/with-db conn
        (fn [db]
          (stage :bound-interaction
                 (fn [] (let [left (d/entid db [:person/id 100])
                        right (d/entid db [:person/id 19791209303398])]
                    (prn :ids [left right])
                    (d/q '[:find ?interaction ?weight
                           :in $ % ?a ?b
                           :where (interaction-half-weight ?a ?b ?interaction ?weight)]
                         db (:rules ic/ic14) left right))))
          (stage :ic14-paths
                 #(apply d/q {:find '[?p1 ?m1 ?m2 ?p2]
                              :in '[$ ?person1-id ?person2-id]
                              :where (pop (where (:query ic/ic14)))}
                         db (rest (inputs :ic14))))
          (stage :ic10-candidates
                 #(apply d/q {:find '[?start ?person]
                              :in '[$ ?start-person-id ?month]
                              :where (pop (where (:query ic/ic10)))}
                         db (inputs :ic10))))))))

(when-let [db-path (first *command-line-args*)]
  (verify-stages db-path))
