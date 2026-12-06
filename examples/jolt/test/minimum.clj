(ns minimum
  (:require [datalevin.core :as d]
            [datalevin.jolt.lmdb :as lmdb]))

(def schema {:item/name {:db/valueType :db.type/string}
             :item/age {:db/valueType :db.type/long}
             :item/tag {:db/valueType :db.type/keyword}
             :item/flag {:db/valueType :db.type/boolean}})

(def data
  [{:db/id 1 :item/name "\ue000" :item/age 1 :item/tag :x :item/flag false}
   {:db/id 2 :item/name "𐀀" :item/age 8 :item/tag :a/x :item/flag true}
   {:db/id 3 :item/name "𐀀" :item/age 8 :item/tag :a/x :item/flag true}])

(def paired-minima
  '[:find (min ?name) (min ?age) (min ?tag) (min ?flag) :in $ ?threshold
    :where [?e :item/name ?name]
           [?e :item/age ?age]
           [?e :item/tag ?tag]
           [?e :item/flag ?flag]
           [(>= ?age ?threshold)]])

(defn verify! [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "MIN fixture mismatch" {:expected expected :actual actual}))))

(defn reject! [query database]
  (verify! true (try (d/q query database)
                     false
                     (catch Exception ex
                       (.startsWith (ex-message ex) "Unsupported Jolt query")))))

(defn projection-checks! [database]
  (let [multiple (d/q paired-minima database 0)
        empty-rel (d/q paired-minima database 10)]
    (verify! true (sequential? multiple))
    (verify! '(("𐀀" 1 :x false)) multiple)
    (verify! true (list? empty-rel))
    (verify! '() empty-rel)
    (verify! ["𐀀" 1]
             (d/q '[:find [(min ?name) (min ?age)]
                    :where [?e :item/name ?name] [?e :item/age ?age]] database))
    (verify! "𐀀" (d/q '[:find (min ?name) . :where [?e :item/name ?name]] database))
    (verify! ["𐀀"] (d/q '[:find [(min ?name) ...] :where [?e :item/name ?name]] database))
    (verify! false (d/q '[:find (min ?flag) . :where [?e :item/flag ?flag]] database))
    (verify! [nil]
             (d/q '[:find [(min ?value) ...] :in $ ?value :where [?e :item/flag true]] database nil))
    (verify! nil (d/q '[:find (min ?age) . :where [?e :item/age ?age] [?e :item/name "missing"]] database))
    (verify! nil (d/q '[:find [(min ?age) (min ?name)]
                        :where [?e :item/age ?age] [?e :item/name ?name] [(> ?age 10)]] database))
    (verify! [] (d/q '[:find [(min ?age) ...] :where [?e :item/age ?age] [(> ?age 10)]] database))
    (verify! #{[1] [8]} (d/q '[:find ?age :where [?e :item/age ?age]] database))
    (verify! #{[1 1] [2 8] [3 8]} (set (d/q '[:find ?e (min ?age) :where [?e :item/age ?age]] database)))
    (verify! [[8]] (vec (d/q '[:find (max ?age) :where [?e :item/age ?age]] database)))
    (doseq [query ['[:find (min 2 ?age) :where [?e :item/age ?age]]
                   '[:find (+ (min ?age) 1) :where [?e :item/age ?age]]]]
      (reject! query database))
    (prn {:minimum multiple :empty-relation empty-rel})))

(let [[dir] *command-line-args*]
  (with-open [conn (d/create-conn dir schema)]
    (d/transact! conn data))
  (with-open [conn (d/get-conn dir)]
    (let [old (d/db conn)
          reduce-entries lmdb/reduce-entries
          ranges (atom [])]
      (with-redefs [lmdb/reduce-entries (fn [txn start stop f acc]
                                         (swap! ranges conj start)
                                         (reduce-entries txn start stop f acc))]
        (projection-checks! old))
      (verify! true (boolean (some #(.startsWith % "a/") @ranges)))
      (verify! false (boolean (some #(.startsWith % "e/") @ranges)))
      (d/transact! conn [[:db/add 2 :item/age -2]])
      (verify! '(["𐀀" 1 :x false]) (d/q paired-minima old 0))
      (verify! '(["𐀀" -2 :x false]) (d/q paired-minima (d/db conn) -10)))))
