(require '[datalevin.core :as d] '[datalevin.jolt.lmdb :as lmdb])
(let [path (first *command-line-args*)
      schema {:v {:db/valueType :db.type/string} :ref {:db/valueType :db.type/ref}}
      visits (atom 0)
      source (fn [] (eduction (map (fn [e]
                                     (swap! visits inc)
                                     (d/datom e :v (str e "-" (apply str (repeat 100 "x"))))))
                               (range 1 10002)))]
  (with-open [c (d/create-conn path schema {:kv-opts {:mapsize 1}})]
    (let [before @c
          after (d/fill-db before (source))]
      (assert (= 10001 @visits))
      (assert (= (inc (:revision before)) (:revision after)))
      (assert (= 10001 (d/count-datoms after nil :v nil)))
      (assert (= 0 (d/count-datoms before nil :v nil))))
    (let [bad (eduction (map (fn [e] (if (= e 6000) (d/datom e :v 42) (d/datom e :v "rollback"))))
                         (range 1 10002))]
      (assert (try (d/fill-db @c bad) false (catch Exception _ true)))
      (assert (empty? (d/q '[:find ?e :where [?e :v "rollback"]] @c))))
    (let [input (concat [(d/datom 10300 :ref -1)]
                        (map #(d/datom % :v "many") (range 10301 14500))
                        [(d/datom -1 :v "shared")])]
      (d/fill-db @c input)
      (assert (= #{["shared"]} (d/q '[:find ?v :where [10300 :ref ?e] [?e :v ?v]] @c)))))
  (with-open [c (d/get-conn path)]
    (assert (= 10001 (count (filter #(.endsWith ^String (:v %) "xxx") (d/datoms @c :ave :v))))))
  (println "BOUNDED-BULK-FILL-PASSED"))
