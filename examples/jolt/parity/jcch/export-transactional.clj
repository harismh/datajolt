(require '[clojure.java.io :as io]
         '[datalevin-tpch.common :as common]
         '[datalevin-tpch.datalevin :as original])
(import '[java.io BufferedOutputStream DataOutputStream])

(def codes {:db.type/ref "r" :db.type/long "l" :db.type/double "d"
            :db.type/string "s" :db.type/tuple "t"})

(defn emit! [^DataOutputStream out ids {:keys [e a v]}]
  (.writeLong out (long e))
  (.writeByte out (int (ids a)))
  (case (:db/valueType (original/schema a))
    :db.type/string (let [bytes (.getBytes ^String v "UTF-8")]
                      (.writeInt out (alength bytes))
                      (.write out bytes))
    :db.type/double (.writeDouble out (double v))
    :db.type/tuple (do
                    (assert (= 2 (count v)))
                    (.writeLong out (long (first v)))
                    (.writeLong out (long (second v))))
    (.writeLong out (long v))))

(let [[source output] *command-line-args*
      dst (io/file output)
      rows (partial common/tbl-rows source)
      layout (original/entity-layout rows)
      attrs (vec (sort (keys original/schema)))
      ids (zipmap attrs (range))]
  (assert (.mkdir dst) "Expected a fresh canonical stream directory")
  (spit (io/file dst "schema.edn") (str (pr-str original/schema) "\n"))
  (spit (io/file dst "layout.edn") (str (pr-str layout) "\n"))
  (with-open [out (io/writer (io/file dst "schema.tsv"))]
    (doseq [a attrs]
      (.write out (str a "\t" (codes (:db/valueType (original/schema a))) "\n"))))
  (with-open [log (io/writer (io/file dst "tables.ednl"))]
    (doseq [table common/table-order]
      (let [row-datoms (#'original/table-row-datoms layout table)
            facts (volatile! 0)
            count-rows (volatile! 0)
            through (System/nanoTime)]
        (with-open [out (DataOutputStream.
                          (BufferedOutputStream. (io/output-stream (io/file dst (str table ".bin"))) 1048576))]
          (rows table (fn [input]
                        (run! (fn [row]
                                (doseq [datom (row-datoms (vswap! count-rows inc) row)]
                                  (emit! out ids datom)
                                  (vswap! facts inc)))
                              input))))
        (assert (= @count-rows (get-in layout [table :rows])))
        (let [receipt {:table table :rows @count-rows :datoms @facts
                       :export-ms (/ (- (System/nanoTime) through) 1e6)}]
          (prn receipt)
          (.write log (str (pr-str receipt) "\n"))
          (.flush log))))))
(shutdown-agents)
