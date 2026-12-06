(require '[datalevin.core :as d]
         '[datalevin.jolt.lmdb :as lmdb]
         '[datalevin.jolt.posting-join :as posting]
         '[datalevin.jolt.sparse :as sparse])
(def sample [4398056519945 35184382097442 13194149534437 10007593 21990242564616 10007100 15393172789959 4398056519825])
(let [[store output] *command-line-args*
      snapshot-reader (ns-resolve 'datalevin.core 'with-snapshot-txn)
      field-var (ns-resolve 'datalevin.jolt.sparse 'project-refs)
      project-ref @field-var
      full-get lmdb/lookup
      make-projector sparse/current-ref-reader]
  (with-open [conn (d/get-conn store)]
    (d/with-db conn
      (fn [db]
        (snapshot-reader
          db
          (fn [txn _]
            (let [run (fn [projection?]
                        (let [counts (volatile! {})
                              lookup-ns (volatile! 0)
                              lookup-count (volatile! 0)
                              start (System/nanoTime)
                              rows
                              (with-redefs-fn
                                {field-var
                                 (fn [raw {:keys [field] :as details}]
                                   (let [result (project-ref raw details)
                                         kind (cond (= :datalevin.jolt.sparse/fallback result) :fallback
                                                    (nil? result) :absent
                                                    :else :projected)]
                                     (vswap! counts update-in [field kind] (fnil inc 0))
                                     result))
                                 #'lmdb/lookup
                                 (fn [native key]
                                   (let [begin (System/nanoTime)
                                         raw (full-get native key)]
                                     (vswap! lookup-ns + (- (System/nanoTime) begin))
                                     (vswap! lookup-count inc)
                                     raw))
                                 #'sparse/current-ref-reader (if projection? make-projector (constantly nil))}
                                (fn []
                                  (let [bridge (posting/bridge-reader txn (:schema db))]
                                    (mapv (fn [owner]
                                            (count (bridge :hasMember/person :hasMember/forum
                                                           :message/hasCreator :message/isContainedIn owner)))
                                          sample))))]
                          {:projection? projection? :rows rows :property-counts @counts
                           :lookup-count @lookup-count :lookup-ms (/ @lookup-ns 1e6)
                           :total-ms (/ (- (System/nanoTime) start) 1e6)}))
                  results (mapv run [false true true false])]
              (assert (apply = (map :rows results)))
              (spit output (str (pr-str results) "\n"))
              (doseq [row results] (prn row))
              (println "SF1-BRIDGE-DECODE-PROFILE-OK"))))))))
