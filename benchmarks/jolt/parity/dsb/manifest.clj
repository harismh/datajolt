(require '[clojure.edn :as edn]
         '[clojure.java.io :as io]
         '[datalevin-tpcds.data :as data]
         '[datalevin-tpcds.query :as compiler])

(defn storage-columns [workload queries]
  (let [attrs (into #{} (mapcat :attrs) queries)]
    (into (sorted-map)
          (keep (fn [[table cols]]
                  (let [used (filterv (fn [[_ spec]] (or (:primary? spec) (attrs (:attr spec))))
                                      (map-indexed vector cols))]
                    (when (seq used) [table used]))))
          (:tables workload))))

(let [[root oracle output] *command-line-args*
      {:keys [manifest] :as workload} (data/read-workload root)
      queries (compiler/workload-queries workload)
      expected (edn/read-string (slurp oracle))
      columns (storage-columns workload queries)
      cases (mapv #(assoc (dissoc % :postgres :sqlite) :expected (get expected (:label %))) queries)]
  (assert (= 480 (count expected) (count cases)))
  (assert (= (set (keys expected)) (set (map :label cases))))
  (assert (= 1 (:scale manifest)))
  (assert (= 42 (:seed manifest)))
  (assert (= 32 (:streams manifest)))
  (spit output (pr-str {:source manifest :cases cases
                        :bases (:bases workload)
                        :columns columns}))
  (println "DSB-MANIFEST-OK" (count cases) (reduce + (map count (vals columns)))))
