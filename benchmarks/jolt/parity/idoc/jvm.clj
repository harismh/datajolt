(ns idoc-parity.jvm
  (:require [datalevin.core :as d]))

(def schema {:mem/doc {:db/valueType :db.type/idoc
                       :db/domain "idoc-parity"}})
(def fixture (clojure.edn/read-string (slurp (System/getenv "IDOC_PARITY_FIXTURE"))))
(def query '[:find ?e :in $ ?q
             :where [(idoc-match $ :mem/doc ?q nil) [[?e _ _]]]])

(defn ids [db spec]
  (into (sorted-set) (map first) (d/q query db spec)))

(let [[dir] *command-line-args*]
  (with-open [conn (d/create-conn dir schema)]
    (d/transact! conn [{:db/id 1 :mem/doc fixture}])
    (let [db (d/db conn)]
      (assert (= #{1} (ids db {:profile {:lang "ja"}})))
      (assert (= #{1} (ids db {:facts {:? "TOK"}})))
      (assert (= #{1} (ids db {:* {:entity {:name "acme"}}})))
      (assert (= #{1} (ids db {:events {:tags "urgent"}})))
      (assert (= #{1} (ids db (list '< 0.4 [:stats :score] 0.6))))
      (prn {:phase :initial :nested (ids db {:profile {:lang "ja"}})
            :wildcard-one (ids db {:facts {:? "TOK"}})
            :wildcard-depth (ids db {:* {:entity {:name "acme"}}})
            :array (ids db {:events {:tags "urgent"}})
            :range (ids db (list '< 0.4 [:stats :score] 0.6))
            :entity (select-keys (d/entity db 1) [:db/id :mem/doc])})
      (d/transact! conn [[:db.fn/patchIdoc 1 :mem/doc
                          [[:set [:profile :lang] "fr"]
                           [:set [:stats :score] 0.9]]]])))
  (with-open [conn (d/get-conn dir schema)]
    (let [db (d/db conn)]
      (assert (= #{} (ids db {:profile {:lang "ja"}})))
      (assert (= #{1} (ids db {:profile {:lang "fr"}})))
      (assert (= #{} (ids db (list '< 0.4 [:stats :score] 0.6))))
      (assert (= #{1} (ids db (list '< 0.8 [:stats :score] 1.0))))
      (prn {:phase :reopened :old-nested (ids db {:profile {:lang "ja"}})
            :new-nested (ids db {:profile {:lang "fr"}})
            :old-range (ids db (list '< 0.4 [:stats :score] 0.6))
            :new-range (ids db (list '< 0.8 [:stats :score] 1.0))
            :document (:mem/doc (d/entity db 1))})))
  (shutdown-agents))
