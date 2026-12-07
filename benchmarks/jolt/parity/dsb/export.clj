(require '[clojure.edn :as edn]
         '[clojure.java.io :as io]
         '[datalevin-tpcds.data :as data])
(import '[java.io BufferedOutputStream DataOutputStream]
        '[java.nio.charset StandardCharsets])

(defn wire-type [{:keys [reference type]}]
  (if reference "r" (case type (:long :date) "l" :double "d" :string "s")))

(defn emit! [^DataOutputStream out ordinal eid spec value]
  (.writeLong out (long eid))
  (.writeByte out (int ordinal))
  (case (wire-type spec)
    "s" (let [data (.getBytes ^String value StandardCharsets/UTF_8)]
          (.writeInt out (alength data))
          (.write out data))
    "d" (.writeDouble out (double value))
    "l" (.writeLong out (long value))
    "r" (.writeLong out (data/entity-id (:base spec) value))))

(defn emit-table! [workload table columns ordinals ^DataOutputStream out]
  (let [pk (first (keep-indexed #(when (:primary? %2) %1) (get-in workload [:tables table])))
        base (get-in workload [:bases table])
        rows (volatile! 0)
        facts (volatile! 0)]
    (data/with-rows
      workload table
      (fn [input]
        (run!
          (fn [^objects row]
            (let [ordinal (vswap! rows inc)
                  key (if (some? pk) (Long/parseLong (aget row pk)) ordinal)
                  eid (data/entity-id base key)]
              (doseq [[i info] columns
                      :let [v (data/parse-field info (aget row i))]
                      :when (some? v)]
                (emit! out (ordinals (:attr info)) eid info v)
                (vswap! facts inc))))
          input)))
    {:rows @rows :facts @facts}))

(let [[root manifest-file output] *command-line-args*
      workload (data/read-workload root)
      manifest (edn/read-string (slurp manifest-file))
      specs (mapcat (fn [[_ cols]] (map second cols)) (:columns manifest))
      attrs (mapv :attr specs)
      ordinals (zipmap attrs (range))
      dst (io/file output)]
  (assert (= (:source manifest) (:manifest workload)))
  (assert (= (count (distinct attrs)) (count attrs)))
  (assert (<= (count attrs) 256) "Canonical wire attribute limit")
  (assert (.mkdir dst) "Expected a fresh canonical fact output directory")
  (with-open [out (io/writer (io/file dst "schema.tsv"))]
    (doseq [spec specs]
      (.write out (str (:attr spec) "\t" (wire-type spec) "\n"))))
  (with-open [out (DataOutputStream. (BufferedOutputStream. (io/output-stream (io/file dst "facts.bin"))
                                                          (* 1024 1024)))]
    (let [result (into (sorted-map)
                       (map (fn [[table columns]]
                              (let [counts (emit-table! workload table columns ordinals out)]
                                (println "DSB-EXPORT-TABLE" table counts)
                                [table counts])))
                       (:columns manifest))]
      (spit (io/file dst "counts.edn") (pr-str result))
      (println "DSB-EXPORT-OK" (reduce + (map :facts (vals result)))))))
