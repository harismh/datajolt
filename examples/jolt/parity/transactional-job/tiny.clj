(require '[datalevin.core :as d])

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
  (let [conn (d/create-conn dbpath schema {:wal? false})]
    (try
      (try
        (d/fill-transactional-columns! conn (str root "/columns") 9)
        (throw (ex-info "Wrong count accepted" {}))
        (catch Exception e
          (assert (= 9 (:expected-facts (ex-data e))))))
      (assert (= 0 (:revision (d/db conn))))
      (assert (empty? (d/datoms (d/db conn) :eav)))
      (let [receipt (d/fill-transactional-columns! conn (str root "/columns") 8)]
        (assert (= {:facts 8 :high-id 52 :revision 1}
                   (select-keys receipt [:facts :high-id :revision]))))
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
  "seed" (do (seed) (println "TRANSACTIONAL-JOB-TINY-SEED-OK"))
  "verify" (do (verify) (println "TRANSACTIONAL-JOB-TINY-REOPEN-OK")))
