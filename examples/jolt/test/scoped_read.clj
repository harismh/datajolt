(ns scoped-read
  (:require [datalevin.core :as d]
            [datalevin.jolt.lmdb :as lmdb]))

(defn check! [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Scoped read check failed" {:expected expected :actual actual}))))

(defn fails? [f]
  (try (f) false (catch Exception _ true)))

(let [[dir] *command-line-args*
      conn (d/create-conn dir {:name {:db/valueType :db.type/string}})
      query '[:find ?e ?name :where [?e :name ?name]]]
  (d/transact! conn [[:db/add 1 :name "before"]])
  (let [normal-before (d/q query @conn)]
    (let [opens (atom 0) closes (atom 0) e-scans (atom 0) queries (atom 0)
          retain lmdb/retain-read release lmdb/release-read reduce-entries lmdb/reduce-entries
          start (System/nanoTime)
          result
          (with-redefs [lmdb/retain-read (fn [handle]
                                          (swap! opens inc)
                                          (retain handle))
                        lmdb/release-read (fn [txn]
                                           (swap! closes inc)
                                           (release txn))
                        lmdb/reduce-entries (fn [txn lower upper f init]
                                              (when (= lower "e/") (swap! e-scans inc))
                                              (reduce-entries txn lower upper f init))]
            (let [actual (d/with-db conn (fn [database]
                                           (swap! queries inc)
                                           (d/q query database)))]
              (check! normal-before actual)
              (check! [1 1 0 1] [@opens @closes @e-scans @queries])
              (let [elapsed-ms (/ (- (System/nanoTime) start) 1000000.0)]
                {:opens @opens :queries @queries :closes @closes
                 :entity-scans @e-scans :elapsed-ms elapsed-ms})))
          escaped (atom nil)]
      ;; The callback owns the read transaction even while another thread commits.
      (d/with-db conn
        (fn [database]
          (reset! escaped database)
          (check! true (fails? #(d/close conn)))
          (check! false (d/closed? conn))
          (let [writer-result (atom nil)
                writer (Thread. (reify Runnable
                                  (run [_]
                                    (reset! writer-result
                                            (d/transact! conn [[:db/add 1 :name "after"]])))))]
            (.start writer)
            (.join writer)
            (check! true (map? @writer-result))
            (check! #{[1 "before"]} (d/q query database))
            (let [close-result (atom nil)
                  closer (Thread. (reify Runnable
                                    (run [_]
                                      (reset! close-result (fails? #(d/close conn))))))]
              (.start closer)
              (.join closer)
              (check! true @close-result)
              (check! #{[1 "before"]} (d/q query database))))))
      (check! true (fails? #(d/q query @escaped)))
      (check! true (fails? #(get @escaped :entities)))
      (check! #{[1 "after"]} (d/q query @conn))
      (let [opens (atom 0) closes (atom 0)
            retain lmdb/retain-read release lmdb/release-read]
        (with-redefs [lmdb/retain-read (fn [handle]
                                        (swap! opens inc)
                                        (retain handle))
                      lmdb/release-read (fn [txn]
                                         (swap! closes inc)
                                         (release txn))]
          (check! true
                  (fails? #(d/with-db conn
                             (fn [database]
                               (reset! escaped database)
                               (throw (ex-info "callback failure" {}))))))
          (check! [1 1] [@opens @closes])))
      (check! true (fails? #(d/q query @escaped)))
      (check! #{[1 "after"]}
              (d/with-db conn (fn [outer]
                                (d/with-db conn (fn [inner]
                                                  (check! #{[1 "after"]} (d/q query outer))
                                                  (d/q query inner))))))
      (prn {:scoped-read :passed :normal-parity true :writer-snapshot true
            :escaped-rejected true :throw-released true :nested true
            :close-guard true :reader-path result})
      (d/transact! conn
                   (into (mapv (fn [i] [:db/add (+ 2 i) :name (str "distractor-" i)])
                               (range 300))
                         [[:db/add 1000 :name "target"]]))
      (d/close conn)
      (let [env-opens (atom 0) env-closes (atom 0)
            reader-opens (atom 0) reader-releases (atom 0)
            e-scans (atom 0) queries (atom 0)
            open-env lmdb/open close-env lmdb/close-env
            retain lmdb/retain-read release lmdb/release-read
            reduce-entries lmdb/reduce-entries
            start (System/nanoTime)]
        (with-redefs [lmdb/open (fn [& args]
                                  (swap! env-opens inc)
                                  (apply open-env args))
                      lmdb/close-env (fn [handle]
                                       (swap! env-closes inc)
                                       (close-env handle))
                      lmdb/retain-read (fn [handle]
                                         (swap! reader-opens inc)
                                         (retain handle))
                      lmdb/release-read (fn [txn]
                                          (swap! reader-releases inc)
                                          (release txn))
                      lmdb/reduce-entries (fn [txn lower upper f init]
                                            (when (= lower "e/") (swap! e-scans inc))
                                            (reduce-entries txn lower upper f init))]
          (let [reopened (d/create-conn dir {:name {:db/valueType :db.type/string}})]
            (let [rows (d/with-db reopened
                         (fn [database]
                           (swap! queries inc)
                           (d/q '[:find ?e :where [?e :name "target"]] database)))]
              (check! #{[1000]} rows)
              (d/close reopened)
              (check! [1 1 1 1 0 1]
                      [@env-opens @env-closes @reader-opens @reader-releases @e-scans @queries])))
        (prn {:fresh-reopen-path :passed :rows 1 :distractors 300
              :env-opens @env-opens :reader-opens @reader-opens :queries @queries
              :reader-releases @reader-releases :env-closes @env-closes
              :entity-scans @e-scans
              :elapsed-ms (/ (- (System/nanoTime) start) 1000000.0)}))))))
