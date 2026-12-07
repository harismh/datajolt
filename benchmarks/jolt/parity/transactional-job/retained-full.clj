(require '[datalevin.core :as d] '[datalevin.jolt.transactional-columns :as native])

(def path (System/getenv "DATALEVIN_JOB_MUTATION_STORE"))
(def point '[:find ?v . :where [1 :comp-cast-type/kind ?v]])
(def kinds '[:find ?value :where [?e :comp-cast-type/kind ?value]])
(def updated "jolt-transactional-write")
(def original "cast")

(let [conn (d/get-conn path)]
  (try
    (with-redefs [native/entities (fn [& _]
                                   (throw (ex-info "The selective path materialized the entire snapshot" {})))]
      (let [old (d/db conn)
            first-revision (:revision old)
            prepared (d/prepare-q old point)
            baseline (d/q kinds old)
            link-count (d/count-datoms old nil :movie-link/movie nil)]
        (assert (= original (d/q point old) (d/execute-prepared prepared [])))
        (assert (< 4096 link-count))
        (d/with-db conn
          (fn [pinned]
            (let [report (d/transact! conn [[:db/add 1 :comp-cast-type/kind updated]])]
              (assert (= (inc first-revision) (:revision (:db-after report))))
              (assert (= original (d/q point (:db-before report))))
              (assert (= updated (d/q point (:db-after report))))
              (assert (= (conj (disj baseline [original]) [updated])
                         (d/q kinds (:db-after report))))
              (assert (= link-count (d/count-datoms (:db-after report) nil :movie-link/movie nil)))
              (assert (= original (d/q point pinned) (d/q point old)))
              (assert (= updated (d/execute-prepared prepared []))))))
        (d/close conn)
        (assert (= original (d/q point old)))))
    (finally (when-not (d/closed? conn) (d/close conn)))))

(let [conn (d/get-conn path)]
  (try
    (assert (= updated (d/q point (d/db conn))))
    (finally (d/close conn))))

(println "TRANSACTIONAL-JOB-FULL-POINT-WRITE-VERIFIED")
