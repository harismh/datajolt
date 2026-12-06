(binding [*command-line-args* nil] (load-file "constructors.clj"))
(require '[datalevin.core :as d] '[ldbc-snb-bench.schema :as schema])

(let [[dataset path] *command-line-args*
      start (System/nanoTime)
      source-facts (volatile! 0)
      initial (d/empty-db path schema/schema schema/db-opts)]
  (try
    (binding [d/*sparse-fill* true]
      (let [last-db
            (reduce (fn [db [table loader]]
                      (let [start (System/nanoTime)
                            observed (volatile! 0)
                            input (eduction (map (fn [datom] (vswap! observed inc) datom)) (loader dataset))
                            after (d/fill-db db input)]
                        (vswap! source-facts + @observed)
                        (prn {:table table :input @observed :revision (:revision after)
                              :facts (d/count-datoms after nil nil nil)
                              :elapsed-seconds (/ (- (System/nanoTime) start) 1e9)})
                        (flush)
                        after))
                    initial ldbc-constructor-replay/constructors)]
        (assert (= 55085334 @source-facts))
        (assert (= 18 (:revision last-db)))
        (assert (= 55076359 (d/count-datoms last-db nil nil nil)))))
    (finally (d/close-db initial)))
  (let [conn (d/get-conn path)]
    (try
      (d/with-db conn
        (fn [db]
          (assert (= 55076359 (d/count-datoms db nil nil nil)))
          (prn {:verified :sf1-sparse :facts (d/count-datoms db nil nil nil)
                :revision (:revision db) :source-facts @source-facts :whole-seconds (/ (- (System/nanoTime) start) 1e9)})))
      (finally (d/close conn)))))
