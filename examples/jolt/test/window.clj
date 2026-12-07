(require '[datalevin.core :as d])
(let [path (System/getenv "JOLT_WINDOW_DB")
      schema {:rank {:db/valueType :db.type/long} :name {:db/valueType :db.type/string}}
      seed [{:db/id 1 :rank 1 :name "b"} {:db/id 2 :rank 1 :name "a"}
            {:db/id 3 :rank 1 :name "c"} {:db/id 4 :rank 2 :name "m"}]
      q '[:find ?e ?name ?rank :in $ ?lim ?off
          :where [?e :rank ?rank] [?e :name ?name]
          :order-by [?rank :desc 1 :asc] :limit ?lim :offset ?off]
      coll '[:find [?e ...] :where [?e :rank ?rank] :order-by [0 :desc] :limit 2]
      unordered '[:find ?e :where [?e :rank ?r] :limit 2]]
  (with-open [c (d/get-conn path schema)] (d/transact! c seed))
  (with-open [c (d/get-conn path)]
    (let [db (d/db c)
          results [(d/q q db 2 0) (d/q q db 2 1) (d/q q db 2 11) (d/q coll db)]
          window (d/q unordered db)]
      (assert (= [[[4 "m" 2] [2 "a" 1]] [[2 "a" 1] [1 "b" 1]] [] [4 3]] results))
      (assert (and (= 2 (count (set window))) (every? #{[1] [2] [3] [4]} window)))
      (doseq [[lim off] [[0 0] [-1 0] [2 -1] [1.5 0]]]
        (assert (try (d/q q db lim off) false (catch Exception _ true))))
      (println "WINDOW-PASSED" (pr-str results)))))
