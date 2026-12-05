(ns process-visibility
  (:require [datalevin.core :as d]))

(defn expect! [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Unexpected snapshot" {:expected expected :actual actual}))))

(def titles '[:find ?id ?title :where [?id :title ?title]])

(let [[mode dir ready] *command-line-args*]
  (case mode
    "seed"
    (with-open [conn (d/create-conn dir {:title {:db/valueType :db.type/string}})]
      (let [r (d/transact! conn [[:db/add -1 :title "before"]])]
        (expect! 1 (get (:tempids r) -1))))
    "observe"
    (let [before
          (with-open [conn (d/get-conn dir)]
            ;; Capture a *cold* revision. Its first query follows a different
            ;; process's commit, with no prior dereference of its entity data.
            (let [old (d/db conn)]
              (spit ready "ready")
              (expect! "committed" (read-line))
              (expect! #{[1 "before"]} (d/q titles old))
              (expect! #{[1 "after"] [2 "other"]} (d/q titles (d/db conn)))
              old))]
      (expect! #{[1 "before"]} (d/q titles before))
      (println :cold-cross-process-snapshot-and-close-passed))
    "write"
    (with-open [conn (d/get-conn dir)]
      (let [r (d/transact! conn [[:db/add 1 :title "after"] [:db/add -1 :title "other"]])]
        (expect! 2 (get (:tempids r) -1))))))
