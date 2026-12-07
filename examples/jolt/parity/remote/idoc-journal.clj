(require '[clojure.java.io :as io]
         '[datalevin.core :as d]
         '[datalevin.jolt.idoc :as idoc])

(def schema {:doc/value {:db/valueType :db.type/idoc}})
(def ids '[:find ?e :in $ ?spec :where [(idoc-match $ :doc/value ?spec) [[?e _ _]]]])
(def docs '[:find ?e ?doc :in $ ?spec :where [(idoc-match $ :doc/value ?spec) [[?e _ ?doc]]]])
(def spec {:tag "before"})

(defn patch [eid value]
  [:db.fn/patchIdoc eid :doc/value [[:set [:tag] value]]])

(defn check-query!
  ([query snapshot expected verified] (check-query! query snapshot expected verified spec))
  ([query snapshot expected verified form]
   (let [events (atom [])
         result (binding [idoc/*trace* #(swap! events conj %)] (d/q query snapshot form))]
     (assert (= expected result))
     (assert (= [verified] (mapv :verify-count @events))))))

(defn wait-file [path]
  (let [deadline (+ (System/nanoTime) 30000000000)]
    (loop []
      (when-not (.isFile (io/file path))
        (assert (< (System/nanoTime) deadline) (str "Missing marker " path))
        (Thread/sleep 10)
        (recur)))))

(defn read-error [f]
  (try (f) nil (catch clojure.lang.ExceptionInfo e (:error (ex-data e)))))

(defn exercise! [uri ready external-done]
  (let [before #(hash-map :tag "before" :score %)
        pinned (promise)
        committed (promise)]
    (with-open [reader (d/get-conn uri schema)
                writer (d/get-conn uri)]
      (d/transact! writer
        (mapv (fn [eid] {:db/id eid :doc/value (if (< eid 4) (before eid) {:tag "other"})})
              (range 1 65)))
      (let [old @reader
            scoped-query (future
                           (d/with-db reader
                             (fn [view]
                               (deliver pinned view)
                               (assert (= true (deref committed 10000 :timeout)))
                               (check-query! ids view #{[1] [2] [3]} 0))))]
        (let [pinned-view (deref pinned 10000 :timeout)]
          (assert (d/db? pinned-view))
          (try
            (d/transact! writer [(patch 1 "after") [:db/retractEntity 2]])
            (d/transact! writer [{:db/id 65 :doc/value (before 65)}])
            (finally (deliver committed true)))
          @scoped-query
          (assert (= :remote/scope (read-error #(d/q ids pinned-view spec)))))
        ;; Two requests sharing one transport still get the rows for their own query.
        (let [id-only (future (check-query! ids old #{[1] [2] [3]} 3))
              projected (future (check-query! docs old #{[1 (before 1)] [2 (before 2)] [3 (before 3)]} 3))]
          @id-only
          @projected)
        (check-query! docs old #{[1 (before 1)] [2 (before 2)]} 3 '(<= 1 [:score] 2))
        (check-query! ids @reader #{[3] [65]} 0)
        (assert (= (before 2) (:doc/value (d/entity old 2))))
        (d/close-db old)
        (assert (= :remote/handle (read-error #(d/q ids old spec)))))

      (let [old @reader]
        (d/with-transaction [txn writer]
          (d/transact! txn [(patch 3 "aborted")])
          (d/abort-transact txn))
        (d/transact! writer [(patch 65 "after")])
        (check-query! ids old #{[3] [65]} 1))

      (let [old @reader]
        (d/with-transaction [txn writer] (d/transact! txn [(patch 3 "in committed scope")]))
        (d/transact! writer [(patch 1 "before")])
        (check-query! ids old #{[3]} 64))

      (when ready
        (let [old @reader]
          (spit ready "old snapshot received")
          (wait-file external-done)
          (d/transact! writer [(patch 65 "before")])
          (check-query! ids old #{[1]} 64)
          (check-query! ids @reader #{[65]} 0)))

      (let [expected (if ready #{[65]} #{[1]})
            before-schema @reader]
        (d/transact! writer [[:db/add 4 :other/value 0]])
        (d/transact! writer [(patch 4 "after schema change")])
        (check-query! ids before-schema expected 64)
        (let [older-than-journal @reader]
          (dotimes [i 33] (d/transact! writer [[:db/add 4 :other/value (inc i)]]))
          (check-query! ids older-than-journal expected 64))
        (let [before-bulk @reader]
          (d/transact! writer (mapv (fn [eid] {:db/id eid :doc/value {:tag "bulk"}}) (range 66 323)))
          (d/transact! writer [(patch 4 "after bulk")])
          (check-query! ids before-bulk expected 64))))

    (with-open [reader (d/get-conn uri)]
      (check-query! ids @reader (if ready #{[65]} #{[1]}) 0))
    (println "REMOTE-IDOC-JOURNAL-VERIFIED")))

(let [[mode target ready external-done] *command-line-args*]
  (case mode
    "exercise" (exercise! target ready external-done)
    "external" (do
                 (wait-file ready)
                 (with-open [writer (d/get-conn target)]
                   (d/transact! writer [(patch 1 "from external writer")]))
                 (spit external-done "external revision committed")
                 (println "REMOTE-IDOC-EXTERNAL-COMMIT"))))
