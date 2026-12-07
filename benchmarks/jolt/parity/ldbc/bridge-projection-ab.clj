(require '[datalevin.core :as d]
         '[datalevin.jolt.posting-join :as posting]
         '[datalevin.jolt.sparse :as sparse])

(def owners [4398056519945 35184382097442 13194149534437 10007593
             21990242564616 10007100 15393172789959 4398056519825])

(defn compare-projection [db-path out]
  (let [snapshot-reader (ns-resolve 'datalevin.core 'with-snapshot-txn)
        projector sparse/current-ref-reader]
    (with-open [conn (d/get-conn db-path)]
      (d/with-db conn
        (fn [db]
          (snapshot-reader db
            (fn [txn _]
              (let [schema (:schema db)
                    run (fn [selective]
                          (let [bridge (with-redefs [sparse/current-ref-reader
                                                     (if selective projector (constantly nil))]
                                         (posting/bridge-reader txn schema))
                                start (System/nanoTime)
                                rows (mapv (fn [owner]
                                             (set (bridge :hasMember/person :hasMember/forum
                                                          :message/hasCreator :message/isContainedIn owner)))
                                           owners)
                                result {:selective selective :ms (/ (- (System/nanoTime) start) 1e6)
                                        :rows rows}]
                            (prn (assoc (dissoc result :rows) :row-counts (mapv count rows)))
                            (flush)
                            result))
                    measurements (mapv run [false true true false])]
                (assert (apply = (map :rows measurements)))
                (spit out (str (pr-str {:owners owners :observations
                                        (mapv #(dissoc % :rows) measurements)
                                        :rows (:rows (first measurements))}) "\n"))
                (println "SF1-REF-PROJECTION-AB-OK")))))))))

(when-let [[store out] (seq *command-line-args*)]
  (compare-projection store out))
