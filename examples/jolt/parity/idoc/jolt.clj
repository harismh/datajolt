(ns idoc-parity.jolt
  (:require [clojure.string :as str]
            [datalevin.core :as d]
            [datalevin.jolt.lmdb :as lmdb]))

(def schema {:mem/doc {:db/valueType :db.type/idoc :db/domain "idoc-parity"}})
(def query '[:find ?e :in $ ?q :where [(idoc-match $ :mem/doc ?q nil) [[?e _ _]]]])
(def tuple-query
  '[:find ?e ?a ?document :in $ ?q :where [(idoc-match $ :mem/doc ?q nil) [[?e ?a ?document]]]])

(defn ids [db spec] (into #{} (map first) (d/q query db spec)))

(defn check! [expected actual label]
  (when-not (= expected actual)
    (throw (ex-info "IDoc check mismatch" {:label label :expected expected :actual actual}))))

(defn check-index! [db]
  (let [entity-reads (atom 0)
        posting-scans (atom 0)
        lookup lmdb/lookup
        scan lmdb/reduce-entries]
    (with-redefs [lmdb/lookup (fn [txn key]
                               (when (str/starts-with? key "e/") (swap! entity-reads inc))
                               (lookup txn key))
                  lmdb/reduce-entries (fn [txn start end step init]
                                        (when (str/starts-with? start "i/") (swap! posting-scans inc))
                                        (scan txn start end step init))]
      (doseq [spec [{:profile {:lang "ja"}}
                    {:facts {:? "TOK"}}
                    {:* {:entity {:name "acme"}}}
                    {:events {:tags "urgent"}}
                    (list '< 0.4 [:stats :score] 0.6)]]
        (check! #{1} (ids db spec) spec))
      (check! 0 @entity-reads :no-document-fetch-for-proven-id-only-results)
      (check! 10 @posting-scans :one-value-and-one-overflow-probe-per-form))))

(let [[dir] *command-line-args*
      doc (clojure.edn/read-string (slurp (System/getenv "IDOC_PARITY_FIXTURE")))
      giant (apply str (repeat 400 "λ"))
      extra {:profile {:lang "xx" "lang" "ja"}
             :other {:v "ja" :entity {:name "acme"}}
             :facts {"a" {:deeper "TOK"}}
             :events [{:tags ["todo"]}]
             :stats {:score -1.0}
             :large giant}
      old (atom nil)]
  (with-open [conn (d/create-conn dir schema)]
    (d/transact! conn [{:db/id 1 :mem/doc doc}])
    (check-index! @conn)
    (d/transact! conn [{:db/id 2 :mem/doc extra}])
    (reset! old @conn)
    (check! #{1} (ids @conn {:profile {:lang "ja"}}) :literal-path)
    (check! #{1} (ids @conn {:facts {:? "TOK"}}) :one-segment-wildcard)
    (check! #{1 2} (ids @conn {:* {:entity {:name "acme"}}}) :deep-wildcard)
    (check! #{2} (ids @conn (list '< -2.0 [:stats :score] 0.0)) :signed-range)
    (check! #{} (ids @conn (list '< -1.0 [:stats :score] 0.0)) :strict-endpoints)
    (check! #{2} (ids @conn {:large giant}) :oversize-fallback)
    (check! #{[1 :mem/doc doc]} (d/q tuple-query @conn {:profile {:lang "ja"}}) :relation-value)
    (check! "Idoc patch path expects a map"
            (try (d/transact! conn [[:db.fn/patchIdoc 1 :mem/doc
                                    [[:set [:profile :lang] "fr"]
                                     [:set [:stats :score :invalid] 1]]]])
                 nil
                 (catch Exception e (ex-message e)))
            :atomic-invalid-patch)
    (check! #{1} (ids @conn {:profile {:lang "ja"}}) :no-partial-index-update)
    (d/transact! conn [[:db.fn/patchIdoc 1 :mem/doc
                       [[:set [:profile :lang] "fr"]
                        [:set [:stats :score] 0.9]]]
                      [:db.fn/patchIdoc 2 :mem/doc [[:unset [:large]]]]])
    (check! #{1} (ids @old {:profile {:lang "ja"}}) :stale-snapshot)
    (check! #{} (ids @conn {:profile {:lang "ja"}}) :old-posting-removed)
    (check! #{} (ids @conn {:large giant}) :deleted-overflow)
    (d/transact! conn [[:db/retractEntity 2]]))
  (check! #{2} (ids @old {:large giant}) :closed-stale-snapshot)
  (with-open [conn (d/get-conn dir schema)]
    (check! #{1} (ids @conn {:profile {:lang "fr"}}) :new-posting-reopened)
    (check! #{} (ids @conn {:profile {:lang "ja"}}) :old-posting-reopened)
    (check! #{1} (ids @conn {:* {:entity {:name "acme"}}}) :retracted-document-reopened)
    (check! 0.9 (get-in (d/entity @conn 1) [:mem/doc :stats :score]) :point-read)
    (check! nil (d/entity @conn 2) :missing-point-read)))
(println "IDOC-INDEX-REOPEN-OK")
