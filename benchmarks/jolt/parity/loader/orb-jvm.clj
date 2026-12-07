(require '[openrulebench.core :as orb]
         '[openrulebench.datalevin :as backend]
         '[datalevin.core :as d])

(def specs
  (for [[f shapes] [["tc" ["cyclic" "acyclic"]] ["sg" ["cyclic" "acyclic"]]
                    ["join1" ["a" "b1" "b2"]]]
        shape shapes, binding ["ff" "bf" "fb"]]
    (str f ":tiny-" shape "-" binding)))

(defn capture [spec]
  (let [task (orb/require-benchmark-task spec)
        family (:family task)
        data (orb/generate-task-data task)
        opener (case family :tc backend/create-tc-db :sg backend/create-sg-db
                          :join1 backend/create-join1-db)
        conn (opener data)]
    (try
      (let [db (d/db conn)
            facts (set (map (juxt :e :a :v) (d/datoms db :eav)))]
        (assert (= (orb/task-base-fact-count task data) (count facts)))
        {:spec spec :family family :data data :facts facts
         :sha256 (orb/task-data-digest task data)})
      (finally (d/close conn)))))

(spit (first *command-line-args*) (pr-str (mapv capture specs)))
(println "ORB-JVM-LOADER-OK" (count specs))
(shutdown-agents)
