(ns process-visibility
  (:require [datalevin.core :as d]))

(defn expect! [expected actual]
  (when-not (= expected actual) (throw (ex-info "Unexpected snapshot" {:expected expected :actual actual}))))

(let [[mode dir ready] *command-line-args*]
  (case mode
    "observe"
    (with-open [conn (d/create-conn dir {:title {:db/valueType :db.type/string}})]
      (let [first-report (d/transact! conn [[:db/add -1 :title "before"]])
            before (:db-after first-report)]
        (expect! 1 (get (:tempids first-report) -1))
        (spit ready "ready")
        (expect! "committed" (read-line))
        (let [after (d/db conn)
              titles '[:find ?id ?title :where [?id :title ?title]]]
          (expect! #{[1 "before"]} (d/q titles before))
          (expect! #{[1 "after"] [2 "other"]} (d/q titles after)))
        (println :cross-process-refresh-and-prior-snapshot-passed)))
    "write"
    (with-open [conn (d/get-conn dir)]
      (let [r (d/transact! conn [[:db/add 1 :title "after"] [:db/add -1 :title "other"]])]
        (expect! 2 (get (:tempids r) -1))))))
