(require '[clojure.edn :as edn]
         '[clojure.java.io :as io]
         '[datalevin-tpch.common :as common]
         '[datalevin-tpch.datalevin :as original])
(import '[java.io BufferedOutputStream DataOutputStream]
        '[java.nio.charset StandardCharsets])

(defn query-attributes [cases]
  (into #{}
        (keep (fn [x] (when (and (vector? x) (symbol? (first x))
                                  (keyword? (second x))
                                  (contains? original/schema (second x)))
                         (second x))))
        (mapcat #(tree-seq coll? seq (:query %)) cases)))

(defn wire-type [attr]
  (case (get-in original/schema [attr :db/valueType])
    :db.type/ref "r"
    :db.type/long "l"
    :db.type/double "d"
    :db.type/string "s"))

(defn emit! [^DataOutputStream out ids {:keys [e a v]}]
  (.writeLong out (long e))
  (.writeByte out (int (ids a)))
  (case (wire-type a)
    "s" (let [value (.getBytes ^String v StandardCharsets/UTF_8)]
          (.writeInt out (alength value))
          (.write out value))
    "d" (.writeDouble out (double v))
    ("r" "l") (.writeLong out (long v))))

(let [[data-dir manifest-file output] *command-line-args*
      cases (edn/read-string (slurp manifest-file))
      attrs (sort (query-attributes cases))
      ids (zipmap attrs (range))
      rows (partial common/tbl-rows data-dir)
      layout (original/entity-layout rows)
      dst (io/file output)]
  (assert (= 44 (count cases)))
  (assert (<= (count attrs) 256))
  (assert (.mkdir dst) "Expected fresh canonical output directory")
  (with-open [out (io/writer (io/file dst "schema.tsv"))]
    (doseq [a attrs]
      (.write out (str a "\t" (wire-type a) "\n"))))
  (with-open [out (DataOutputStream. (BufferedOutputStream. (io/output-stream (io/file dst "facts.bin"))
                                                          (* 1024 1024)))]
    (let [emit-table
          (fn [table]
            (let [row-datoms (#'original/table-row-datoms layout table)
                  fact-count (volatile! 0)
                  row-count (volatile! 0)]
              (rows table
                    (fn [input]
                      (run! (fn [row]
                              (let [n (vswap! row-count inc)]
                                (doseq [d (row-datoms n row)
                                        :when (and (ids (:a d)) (some? (:v d)))]
                                  (emit! out ids d)
                                  (vswap! fact-count inc))))
                            input)))
              (assert (= @row-count (get-in layout [table :rows])))
              (println "JCCH-EXPORT-TABLE" table @row-count @fact-count)
              [table {:rows @row-count :facts @fact-count}]))
          observed (into (sorted-map) (map emit-table) common/table-order)]
      (spit (io/file dst "counts.edn") (pr-str observed))
      (spit (io/file dst "layout.edn") (pr-str layout))
      (println "JCCH-EXPORT-OK" (count attrs) (reduce + (map :facts (vals observed)))))))
(shutdown-agents)
