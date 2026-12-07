(require '[datalevin.core :as d] '[datalevin.jolt.lmdb :as lmdb])
(let [path (or (first *command-line-args*) (System/getenv "JOLT_GROW_DB"))
      schema {:x {:db/valueType :db.type/string}}
      large (mapv (fn [id] [:db/add id :x (str id "-" (apply str (repeat 160 "z")))]) (range 1 6001))]
  (with-open [c (d/create-conn path schema {:kv-opts {:mapsize 1}})]
    (let [h @(.-env c) original (lmdb/map-size h)]
      (d/with-db c (fn [view]
                     (let [failure (try (d/transact! c large) nil (catch Exception e e))]
                       (assert (= -30792 (:code (ex-data failure))))
                       (assert (= original (lmdb/map-size h)))
                       (assert (zero? (d/count-datoms view nil :x nil))))))
      (let [report (d/transact! c large)]
        (assert (= 6000 (count (:tx-data report))))
        (assert (> (lmdb/map-size h) original))
        (assert (= 6000 (d/count-datoms (d/db c) nil :x nil))))))
  (with-open [c (d/get-conn path)] (assert (= 6000 (d/count-datoms (d/db c) nil :x nil))))
  (let [second-path (str path "-capacity")]
    (with-open [c (d/create-conn second-path schema {:kv-opts {:mapsize 640}})]
      (d/transact! c [[:db/add 1 :x "small"]]))
    (with-open [c (d/get-conn second-path)]
      (assert (= (* 640 1048576) (lmdb/map-size @(.-env c))))))
  (println "MAP-GROWTH-PASSED"))
