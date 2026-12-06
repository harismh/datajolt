(ns cursor-join
  (:require [clojure.java.shell :as shell]
            [datalevin.core :as d]
            [datalevin.jolt.lmdb :as lmdb]))

(def size 511)
(def selected 377)
(def schema {:cursor/cohort {:db/valueType :db.type/keyword}
             :cursor/label {:db/valueType :db.type/string}})
(def join-query
  '[:find ?e ?label :in $ ?cohort
    :where [?e :cursor/label ?label]
           [?e :cursor/cohort ?cohort]
           [(not= ?label "")]])

(defn verify! [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Cursor join fixture mismatch" {:expected expected :actual actual}))))

(defn label-result [label]
  #{[selected label]})

(defn seed! [path]
  (with-open [conn (d/create-conn path schema)]
    (d/transact! conn
                 (into [[:db/add selected :cursor/cohort :rare]]
                       (map (fn [e] [:db/add e :cursor/label (str "Entity-" e)]))
                       (range 1 (inc size))))))

(defn writer! [jolt path label]
  (let [{:keys [exit err]} (shell/sh jolt "run" "test/cursor_join.clj" "write" path label)]
    (when-not (zero? exit)
      (throw (ex-info "Independent writer failed" {:exit exit :stderr err})))))

(defn measure! [reads f]
  (reset! reads {})
  (let [result (f)]
    [result @reads]))

(defn observe! [path jolt]
  (let [reads (atom {})
        before-entity (atom nil)
        retain-read lmdb/retain-read
        release-read lmdb/release-read
        lookup lmdb/lookup
        reduce-entries lmdb/reduce-entries
        open-dbi lmdb/open-dbi
        cursor-get lmdb/cursor-get
        record! (fn [k] (swap! reads update k (fnil inc 0)))]
    (with-redefs [lmdb/open-dbi (fn [txn name flags out]
                                 (record! :dbi-opens)
                                 (open-dbi txn name flags out))
                  lmdb/retain-read (fn [env]
                                    (let [txn (retain-read env)]
                                      (record! :readers-opened)
                                      txn))
                  lmdb/release-read (fn [txn]
                                      (release-read txn)
                                      (record! :readers-released))
                  lmdb/lookup (fn [txn key]
                                (if (.startsWith key "e/")
                                  (do
                                    (record! :entity-points)
                                    (when-let [run @before-entity]
                                      (reset! before-entity nil)
                                      (run)))
                                  (record! :metadata-points))
                                (lookup txn key))
                  lmdb/reduce-entries (fn [txn lower upper f init]
                                        (let [kind (if (.startsWith lower "a/") :ave-rows :entity-rows)]
                                          (reduce-entries txn lower upper
                                                          (fn [acc key value]
                                                            (record! kind)
                                                            (f acc key value))
                                                          init)))
                  lmdb/cursor-get (fn [cursor key value op]
                                    (record! :cursor-visits)
                                    (cursor-get cursor key value op))]
      (let [[conn reopen] (measure! reads #(d/get-conn path))]
        (try
          (let [[old captured] (measure! reads #(d/db conn))]
            ;; Open reads the WAL configuration key and the Datalog schema header.
            (verify! {:metadata-points 2 :dbi-opens 1} reopen)
            (verify! {:metadata-points 1 :readers-opened 1} captured)
            (let [[same warm] (measure! reads #(d/db conn))]
              (verify! true (identical? old same))
              (verify! {:metadata-points 1 :readers-opened 1 :readers-released 1} warm))
            ;; Both writers commit without the reader materializing its entity map.
            (writer! jolt path "First independent commit")
            (reset! before-entity #(writer! jolt path "Second independent commit"))
            (let [[old-result query-reads] (measure! reads #(d/q join-query old :rare))
                  [fresh replaced] (measure! reads #(d/db conn))]
              (verify! (label-result "Entity-377") old-result)
              (verify! {:ave-rows 1 :cursor-visits 2 :entity-points 1} query-reads)
              (verify! nil @before-entity)
              (verify! {:metadata-points 1 :readers-opened 1 :readers-released 1
                        :entity-rows size :cursor-visits (inc size)} replaced)
              (let [[stale stale-reads] (measure! reads #(d/q join-query old :rare))
                    [live live-reads] (measure! reads #(d/q join-query fresh :rare))
                    [_ closed] (measure! reads #(d/close conn))]
                (verify! (label-result "Entity-377") stale)
                (verify! {:metadata-points 1} stale-reads)
                (verify! (label-result "Second independent commit") live)
                (verify! query-reads live-reads)
                (verify! {:readers-released 1 :entity-rows size :cursor-visits (inc size)} closed)
                (writer! jolt path "After close")
                (verify! [(label-result "Second independent commit") {}]
                         (measure! reads #(d/q join-query fresh :rare)))
                (prn {:facts (inc size) :entities size
                      :cold-reopen reopen :cold-db captured :cold-query query-reads
                      :replace replaced :stale-query stale-reads :close closed}))))
          (finally (d/close conn)))))))

(defn close-error! [path]
  (let [conn (d/get-conn path)
        database (d/db conn)
        released (atom 0)
        closed (atom 0)
        release-read lmdb/release-read
        close-env lmdb/close-env
        failure (with-redefs [lmdb/reduce-entries (fn [& _]
                                                    (throw (ex-info "injected materialization failure" {})))
                              lmdb/release-read (fn [txn]
                                                  (release-read txn)
                                                  (swap! released inc))
                              lmdb/close-env (fn [env]
                                               (close-env env)
                                               (swap! closed inc))]
                  (try (d/close conn)
                       (catch Exception ex (ex-message ex))))]
    (verify! ["injected materialization failure" true 1 1]
             [failure (d/closed? conn) @released @closed])
    (verify! "Database snapshot reader is unavailable"
             (try (d/q join-query database :rare)
                  (catch Exception ex (ex-message ex))))
    (with-open [reopened (d/get-conn path)]
      (verify! (label-result "After close") (d/q join-query (d/db reopened) :rare)))))

(defn refresh-retry! [path jolt]
  (with-open [conn (d/get-conn path)]
    (let [old (d/db conn)]
      (writer! jolt path "After failed refresh")
      (verify! "injected refresh failure"
               (with-redefs [lmdb/reduce-entries
                             (fn [& _] (throw (ex-info "injected refresh failure" {})))]
                 (try (d/db conn) (catch Exception ex (ex-message ex)))))
      (verify! (label-result "After close") (d/q join-query old :rare))
      (verify! (label-result "After failed refresh") (d/q join-query (d/db conn) :rare)))))

(let [[mode path arg] *command-line-args*]
  (case mode
    "seed" (seed! path)
    "observe" (try
                (observe! path arg)
                (close-error! path)
                (refresh-retry! path arg)
                (finally (shutdown-agents)))
    "write" (with-open [conn (d/get-conn path)]
              (d/transact! conn [[:db/add selected :cursor/label arg]]))))
