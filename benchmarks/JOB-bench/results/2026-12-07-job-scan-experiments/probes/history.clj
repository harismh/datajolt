(require '[clojure.edn :as edn]
         '[clojure.string :as str]
         '[datalevin.core :as d])
(let [root (System/getenv "GEN_DB")
      store (System/getenv "GEN_TXN")
      schema {:reading/station {:db/valueType :db.type/ref}
              :reading/depot {:db/valueType :db.type/ref}
              :reading/weight {:db/valueType :db.type/long}
              :station/band {:db/valueType :db.type/long}
              :depot/enabled {:db/valueType :db.type/long}}
      [_ form expected :as case] (nth (edn/read-string (slurp (str root "/oracle.edn"))) 2)
      [[reading]] expected
      [_ facts] (str/split (first (str/split-lines (slurp (str root "/catalog.tsv")))) #"\t")
      conn (d/get-conn store schema {:wal? false})]
  (assert (= "dense-2" (first case)))
  (try
    (when (zero? (:revision (d/db conn)))
      (d/fill-transactional-columns! conn root (edn/read-string facts)))
    (assert (= 1 (:revision (d/db conn))))
    (d/with-db conn
      (fn [old]
        (assert (= expected (vec (d/q form old))))
        (let [status (atom nil)
              writer (Thread.
                      (reify Runnable
                        (run [_]
                          (try
                            (reset! status (d/transact! conn [[:db/add reading :reading/weight -1]]))
                            (catch Exception e (reset! status e))))))]
          (.start writer)
          (.join writer)
          (assert (map? @status) (pr-str @status))
          (assert (= expected (vec (d/q form old))) "Pinned reader changed after commit"))))
    (d/with-db conn
      (fn [new]
        (assert (= 2 (:revision new)))
        (assert (= -1 (:reading/weight (d/entity new reading))))))

    (println "JOB-HISTORY-VERIFIED")
    (finally (d/close conn))))
