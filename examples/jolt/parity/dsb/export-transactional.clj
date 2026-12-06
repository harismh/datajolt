(require '[clojure.java.io :as io]
         '[datalevin.core :as d]
         '[datalevin-tpcds.runner :as original])
(import '[java.io BufferedOutputStream DataOutputStream])

(def codes {:db.type/ref "r" :db.type/long "l" :db.type/double "d" :db.type/string "s"})
(def ^:dynamic *table* nil)

(defn emit! [^DataOutputStream out types ids {:keys [e a v]}]
  (.writeLong out (long e))
  (.writeByte out (int (ids a)))
  (case (types a)
    :db.type/string (let [bytes (.getBytes ^String v "UTF-8")]
                      (.writeInt out (alength bytes))
                      (.write out bytes))
    :db.type/double (.writeDouble out (double v))
    (.writeLong out (long v))))

(let [[source output] *command-line-args*
      dst (io/file output)
      types (volatile! nil)
      ids (volatile! nil)
      make-db d/empty-db
      loader @#'original/load-datalog-table
      config (#'original/config {:data-dir source :db-dir (str (io/file dst "empty-jvm-db"))})]
  (assert (.mkdir dst) "Expected fresh DSB transactional export directory")
  (with-open [log (io/writer (io/file dst "tables.ednl"))]
    (with-redefs-fn
      {#'d/empty-db
       (fn [path schema options]
         (let [attrs (sort (keys schema))
               type-map (update-vals schema :db/valueType)]
           (vreset! types type-map)
           (vreset! ids (zipmap attrs (range)))
           (spit (io/file dst "schema.edn") (str (pr-str schema) "\n"))
           (with-open [out (io/writer (io/file dst "schema.tsv"))]
             (doseq [a attrs] (.write out (str a "\t" (codes (type-map a)) "\n"))))
         (make-db path schema options)))
       #'original/load-datalog-table
       (fn [db workload table columns]
         (binding [*table* table] (loader db workload table columns)))
       #'d/fill-db
       (fn [db datoms]
         (let [facts
               (with-open [out (DataOutputStream.
                                 (BufferedOutputStream. (io/output-stream (io/file dst (str *table* ".bin")))
                                                        1048576))]
                 (reduce (fn [n datom]
                           (emit! out @types @ids datom)
                           (inc n))
                         0 datoms))]
           (.write log (str (pr-str {:table *table* :datoms facts}) "\n"))
           (.flush log))
         db)}
      #(#'original/load-datalevin! config))))
(shutdown-agents)
