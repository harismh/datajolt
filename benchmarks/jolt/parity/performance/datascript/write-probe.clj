(ns datalevin-bench.write-probe
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]))

(def schema
  {:follows {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
   :name {:db/valueType :db.type/string}
   :last-name {:db/valueType :db.type/string}
   :sex {:db/valueType :db.type/keyword}
   :age {:db/valueType :db.type/long}
   :salary {:db/valueType :db.type/long}})
(def opts {:wal? false :kv-opts {:inmemory? true :wal? false}})

(defn elapsed-ms [f]
  (let [start (System/nanoTime)
        value (f)]
    [(/ (- (System/nanoTime) start) 1.0e6) value]))

(defn people->datoms [people]
  (into []
        (for [person people
              :let [eid (Long/parseLong (:db/id person))]
              [attr value] person
              :when (not= attr :db/id)]
          (d/datom eid attr value))))

(defn add-one-by-one [people calls eid-fn]
  (let [db (d/empty-db nil schema opts)]
    (reduce
      (fn [db person]
        (reduce (fn [db attr]
                  (swap! calls inc)
                  (d/db-with db [[:db/add (eid-fn (:db/id person)) attr (get person attr)]]))
                db [:name :last-name :sex :age :salary]))
      db people)))

(defn triples [db]
  (into #{} (map (fn [datom] [(:e datom) (:a datom) (:v datom)]))
        (d/datoms db :eav)))

(defn relation-summary [db]
  (let [rows (vec (d/datoms db :eav))]
    {:triple-count (count rows)
     :entity-count (count (set (map :e rows)))
     :attribute-counts (frequencies (map :a rows))
     :attribute-value-counts (frequencies (map (juxt :a :v) rows))
     :triples (into #{} (map (fn [datom] [(:e datom) (:a datom) (:v datom)])) rows)}))

(defn run-probe! [input output revision]
  (let [people (edn/read-string (slurp input))
        _ (assert (= 20000 (count people) (count (set (map :db/id people)))))
        expected (into #{}
                       (for [person people
                             [attr value] person
                             :when (not= attr :db/id)]
                         [(Long/parseLong (:db/id person)) attr value]))
        datom-build (mapv (fn [_] (elapsed-ms #(people->datoms people))) (range 3))
        datoms (second (last datom-build))
        _ (assert (= 100000 (count datoms) (count expected)))
        open-only (mapv (fn [_]
                          (let [[ms db] (elapsed-ms #(d/empty-db nil schema opts))
                                [close-ms _] (elapsed-ms #(d/close-db db))]
                            {:open-ms ms :close-ms close-ms}))
                        (range 5))
        fill-only (mapv (fn [_]
                          (let [db (d/empty-db nil schema opts)
                                [fill-ms filled] (elapsed-ms #(d/fill-db db datoms))
                                [close-ms _] (elapsed-ms #(d/close-db filled))]
                            {:fill-ms fill-ms :close-ms close-ms}))
                        (range 3))
        init-whole (mapv (fn [_]
                           (let [[init-ms db] (elapsed-ms #(d/init-db datoms nil schema opts))
                                 [close-ms _] (elapsed-ms #(d/close-db db))]
                             {:init-ms init-ms :close-ms close-ms}))
                         (range 3))
        init-db (d/init-db datoms nil schema opts)
        init-actual (triples init-db)
        _ (assert (= expected init-actual))
        add-calls (atom 0)
        [original-add-ms original-add-db]
        (elapsed-ms #(add-one-by-one people add-calls identity))
        original-add (relation-summary original-add-db)
        [original-add-close _] (elapsed-ms #(d/close-db original-add-db))
        [same-eid-add-ms same-eid-add-db]
        (elapsed-ms (fn [] (add-one-by-one people (atom 0) (fn [eid] (Long/parseLong eid)))))
        same-eid-add (relation-summary same-eid-add-db)
        [same-eid-add-close _] (elapsed-ms #(d/close-db same-eid-add-db))
        _ (assert (= expected (:triples same-eid-add)))
        calls (atom 0)
        original-add-times (mapv (fn [_]
                          (reset! calls 0)
                          (let [[ms db] (elapsed-ms #(add-one-by-one people calls identity))
                                [close-ms _] (elapsed-ms #(d/close-db db))]
                            {:add-ms ms :close-ms close-ms :db-with-calls @calls}))
                        (range 3))
        [reopen-close-ms _] (elapsed-ms #(d/close-db init-db))
        report {:revision revision
                :input-count (count people)
                :input-id-count (count (set (map :db/id people)))
                :projected-datoms (count datoms)
                :projected-triple-count (count expected)
                :datom-build-ms (mapv first datom-build)
                :open-only open-only
                :fill-only fill-only
                :init-plus-close init-whole
                :original-add-1 {:first-ms original-add-ms
                                 :fact-triples (:triple-count original-add)
                                 :entity-count (:entity-count original-add)
                                 :db-with-calls @add-calls
                                 :same-attribute-values?
                                 (= (frequencies (map (fn [[_ a v]] [a v]) expected))
                                    (:attribute-value-counts original-add))
                                 :same-exact-triples? (= expected (:triples original-add))
                                 :close-ms original-add-close}
                :original-add-1-times original-add-times
                :same-eid-add-1 {:elapsed-ms same-eid-add-ms
                                 :fact-triples (:triple-count same-eid-add)
                                 :entity-count (:entity-count same-eid-add)
                                 :same-exact-triples? (= expected (:triples same-eid-add))
                                 :close-ms same-eid-add-close}
                :init-triples (count init-actual)
                :init-entities (count (set (map first init-actual)))
                :final-init-close-ms reopen-close-ms}]
    (spit output (pr-str report))
    (println "DATASCRIPT-WRITE-PROBE" (pr-str report))))
