(require '[datalevin.core :as d] '[datalevin.jolt.lmdb :as lmdb])

(def schema
  {:person/id {:db/valueType :db.type/long :db/unique :db.unique/identity}
   :person/birth {:db/valueType :db.type/instant}
   :person/edge {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}
   :person/name {:db/valueType :db.type/string}})
(def eid 130000000043)
(def other 5200000000489)
(def birthday #inst "1999-06-13T01:02:03.004Z")
(def new-date #inst "2000-06-13T01:02:03.004Z")
(def query '[:find ?e ?ref :in $ ?date
             :where [?e :person/birth ?date] [?e :person/edge ?ref]])

(let [path (first *command-line-args*)
      db (d/empty-db path schema)
      seeded (binding [d/*sparse-fill* true]
               (d/fill-db db (mapv #(apply d/datom %)
                                  [[eid :person/id 42] [eid :person/birth birthday]
                                   [eid :person/edge other] [eid :person/edge other]
                                   [other :person/name "first"]])))]
  (assert (= 4 (d/count-datoms seeded nil nil nil)))
  (assert (= #{[eid other]} (d/q query seeded birthday)))
  (d/close-db db)
  (let [c (d/get-conn path)]
    (try
      (let [before (d/db c)
            start (inc other)
            invalid (concat (map #(d/datom % :person/name "never committed") (range start (+ start 4096)))
                            [(d/datom start :person/id 42)])
            rejected (try
                       (binding [d/*sparse-fill* true] (d/fill-db before invalid))
                       nil
                       (catch Exception e (ex-message e)))]
        (assert rejected)
        (assert (= 1 (:revision (d/db c))))
        (assert (= 4 (d/count-datoms (d/db c) nil nil nil)))
        (assert (nil? (d/entity (d/db c) start)))
        (d/with-transaction [tx c {}]
          (d/transact! tx [{:db/id eid :person/birth new-date}])
          (assert (= new-date (:person/birth (d/entity (d/db tx) eid))))
          (d/abort-transact tx))
        (assert (= birthday (:person/birth (d/entity (d/db c) eid))))
        (let [report (d/transact! c [{:db/id eid :person/birth new-date :person/edge [start]}])]
          (assert (= 5 (d/count-datoms (:db-after report) nil nil nil)))
          (assert (= #{[eid other]} (d/q query before birthday)))
          (assert (= #{[eid other] [eid start]} (d/q query (:db-after report) new-date)))
          (assert (= (d/entity (:db-before report) eid) (d/entity before eid)))
          (assert (= [new-date] (mapv :v (d/index-range (:db-after report) :person/birth new-date new-date))))
          (assert (= eid (d/entid (:db-after report) [:person/id 42]))))
        (d/close c)
        (assert (= birthday (:person/birth (d/entity before eid))))
        (assert (= #{[eid other]} (d/q query before birthday)))
        (with-redefs-fn
          {(ns-resolve 'datalevin.core 'read-entities)
           (fn [& _] (throw (ex-info "Historical range enumerated the whole entity map" {})))}
          #(do
             (assert (= [birthday] (mapv :v (d/index-range before :person/birth birthday birthday))))
             (assert (= [other] (mapv :v (d/datoms before :ave :person/edge other)))))))
      (finally (when-not (d/closed? c) (d/close c)))))
  (let [c (d/get-conn path)]
    (try
      (assert (= #{[eid other] [eid (inc other)]} (d/q query (d/db c) new-date)))
      (finally (d/close c)))))
(let [path (str (first *command-line-args*) "-growth")
      seen (volatile! 0)
      large (apply str (repeat 1200 "v"))
      db (d/empty-db path {:large {:db/valueType :db.type/string}} {:kv-opts {:mapsize 1}})
      conn (d/get-conn path)]
  (try
    (let [handle @(.-env conn)
          before (lmdb/map-size handle)
          datoms (eduction (map #(do (vswap! seen inc) (d/datom % :large large))) (range 3000))
          after (binding [d/*sparse-fill* true] (d/fill-db db datoms))]
      (assert (= 3000 @seen (d/count-datoms after nil :large nil)))
      (assert (> (lmdb/map-size handle) before))
      (assert (= large (:large (d/entity after 0))))
      (assert (= 0 (d/count-datoms db nil nil nil))))
    (finally (d/close conn) (d/close-db db))))
(println "SPARSE-SF1-TYPED-SNAPSHOT-VERIFIED")
