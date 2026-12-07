(require '[datalevin.core :as d] '[datalevin.jolt.transactional-columns :as native])

(def root (System/getenv "DATALEVIN_TRANSACTIONAL_JOB_TEST"))
(def dbpath (str root "/store"))
(def schema {:film/name {:db/valueType :db.type/string}
             :film/year {:db/valueType :db.type/long}
             :credit/film {:db/valueType :db.type/ref}})
(def films '[:find (min ?title) (min ?year)
             :where [?credit :credit/film ?film]
                    [?film :film/name ?title]
                    [?film :film/year ?year]])
(def original [["First" 2001]])
(def override [["Second" 2001]])

(defn seed []
  (let [conn (d/get-conn dbpath schema {:wal? false})]
    (try
      (try
        (d/fill-transactional-columns! conn (str root "/columns") 9)
        (throw (ex-info "Wrong count accepted" {}))
        (catch Exception e
          (assert (= 9 (:expected-facts (ex-data e))))))
      (assert (= 0 (:revision (d/db conn))))
      (assert (empty? (d/datoms (d/db conn) :eav)))
      (let [as-datoms (fn [rows] (map (fn [[e a v]] (d/datom e a v)) rows))
            first-group [[1 :film/name "Second"] [1 :film/year 2002] [2 :film/name "First"] [2 :film/year 2001]
                         [3 :film/name "Uncredited"]]
            second-group [[50 :credit/film 1] [51 :credit/film 2] [52 :credit/film 2]]
            [prior after] (binding [d/*transactional-column-fill* true]
                            (let [prior (d/fill-db (d/db conn) (as-datoms first-group))]
                              [prior (d/fill-db prior (as-datoms second-group))]))]
        (assert (= [52 2] ((juxt :high-id :revision) after)))
        (assert (= 5 (d/count-datoms prior nil nil nil)))
        (assert (nil? (d/entity prior 50)))
        (assert (empty? (d/q films prior)))
        (assert (= 3 (d/count-datoms after nil :credit/film nil)))
        (assert (= 8 (count (d/datoms after :eav))))
        (let [rejected? (binding [d/*transactional-column-fill* true]
                          (try
                            (d/fill-db after (as-datoms [[60 :credit/film 1]]))
                            false
                            (catch Exception e
                              (contains? (ex-data e) :expected-facts))))]
          (assert rejected?)
          (assert (= 2 (:revision (d/db conn))))
          (assert (nil? (d/entity (d/db conn) 60)))))
      (finally (d/close conn)))))

(defn verify []
  (let [conn (d/get-conn dbpath)]
    (try
      (d/with-db conn
        (fn [db]
          (assert (= original (d/q films db)))
          (assert (= {:db/id 2 :film/year 2001 :film/name "First"} (d/entity db 2)))
          (assert (nil? (d/entity db 4)))))
      (let [old (d/db conn)
            prepared (d/prepare-q old films)]
        (assert (= original (d/execute-prepared prepared [])))
        (d/with-transaction [tx conn {}]
          (d/transact! tx [[:db/add 2 :film/name "Third"]])
          (assert (= override (d/q films (d/db tx))))
          (d/abort-transact tx))
        (assert (= original (d/q films (d/db conn))))
        (let [report (d/transact! conn [[:db/add 2 :film/name "Third"]
                                       [:db/retractEntity 3]])]
          (assert (= override (d/q films (:db-after report))))
          (assert (= original (d/q films (:db-before report))))
          (assert (= original (d/q films old)))
          (assert (= override (d/execute-prepared prepared [])))
          (assert (nil? (d/entity (d/db conn) 3))))
        (d/close conn)
        (assert (= original (d/q films old))))
      (finally (when-not (d/closed? conn) (d/close conn)))))
  (let [conn (d/get-conn dbpath)]
    (try
      (assert (= override (d/q films (d/db conn))))
      (assert (nil? (d/entity (d/db conn) 3)))
      (finally (d/close conn)))))

(case (System/getenv "DATALEVIN_TRANSACTIONAL_JOB_PHASE")
  "interrupt" (let [conn (d/create-conn (str root "/store") schema {:wal? false})
                    stage! native/stage!]
                (with-redefs [native/stage! (fn [txn dir group]
                                             (stage! txn dir group)
                                             (.halt (Runtime/getRuntime) 77))]
                  (d/fill-transactional-columns! conn (str root "/columns") 8)))
  "seed" (do (seed) (println "TRANSACTIONAL-JOB-TINY-SEED-OK"))
  "verify" (do (verify) (println "TRANSACTIONAL-JOB-TINY-REOPEN-OK")))
