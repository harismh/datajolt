(require '[datalevin.core :as d])

(def new-value "sparse-full-mutation-control")
(def lookup [:person/id 14])
(def by-eid '[:find ?browser . :in $ ?e
              :where [?e :person/browserUsed ?browser]])

(let [[path] *command-line-args*
      conn (d/get-conn path)]
  (try
    (with-redefs-fn
      {(ns-resolve 'datalevin.core 'read-entities)
       (fn [& _] (throw (ex-info "Full sparse mutation enumerated all entities" {})))}
      (fn []
        (let [before (d/db conn)
              e (d/entid before lookup)
              previous (d/q by-eid before e)
              prepared (d/prepare-q before by-eid)]
          (assert (and e (string? previous) (not= previous new-value)))
          (assert (= 55076359 (d/count-datoms before nil nil nil)))
          (d/with-db conn
            (fn [pinned]
              (let [report (d/transact! conn [{:db/id e :person/browserUsed new-value}])
                    after (:db-after report)]
                (assert (= (inc (:revision before)) (:revision after)))
                (assert (= previous (d/q by-eid pinned e)))
                (assert (= previous (d/q by-eid (:db-before report) e)))
                (assert (= new-value (d/q by-eid after e)))
                (assert (= new-value (d/execute-prepared prepared [e])))
                (assert (= 55076359 (d/count-datoms after nil nil nil))))))
          (d/close conn)
          (assert (= previous (:person/browserUsed (d/entity before e)))))))
    (finally (when-not (d/closed? conn) (d/close conn)))))

(let [conn (d/get-conn (first *command-line-args*))]
  (try
    (let [db (d/db conn)]
      (assert (= new-value (d/q by-eid db (d/entid db lookup)))))
    (finally (d/close conn))))
(println "SPARSE-SF1-FULL-MUTATION-VERIFIED")
