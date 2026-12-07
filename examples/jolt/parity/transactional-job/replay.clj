(require '[clojure.edn :as edn] '[clojure.java.io :as io] '[clojure.string :as str]
         '[datalevin.core :as d])

(def root (System/getenv "DATALEVIN_TRANSACTIONAL_JOB_ROOT"))
(def source (System/getenv "DATALEVIN_JOB_ORACLE"))
(def dbpath (str root "/store"))
(def facts 277878454)
(def types {"s" :db.type/string "l" :db.type/long "r" :db.type/ref})
(defn read-manifest [file]
  (with-open [in (io/reader file)]
    (into {} (map (fn [line]
                    (let [[attr type] (str/split line #"\s+")]
                      [(edn/read-string attr) {:db/valueType (types type)}])))
          (line-seq in))))

(defn seed []
  (let [schema (read-manifest (str source "/schema.tsv"))
        conn (d/create-conn dbpath schema {:wal? false :kv-opts {:wal? false :mapsize 12288}})]
    (try
      (let [receipt (d/fill-transactional-columns! conn (str root "/columns") facts)]
        (assert (= facts (:facts receipt)))
        (spit (str root "/admission.edn") (str (pr-str receipt) "\n"))
        (println "TRANSACTIONAL-JOB-ADMITTED" (:facts receipt) (:revision receipt)))
      (finally (d/close conn)))))

(defn seed-canonical []
  (let [manifest (str source "/schema.tsv")
        file (System/getenv "DATALEVIN_JOB_FACTS")
        schema (read-manifest manifest)
        initial (d/empty-db dbpath schema {:closed-schema? true :kv-opts {:mapsize 100000}})]
    (try
      (let [stream (d/canonical-datoms file manifest facts)
            after (binding [d/*transactional-column-fill* true] (d/fill-db initial stream))]
        (assert (= :done (d/analyze after)))
        (assert (= facts (d/count-datoms after nil nil nil)))
        (spit (str root "/admission.edn")
              (str (pr-str {:facts facts :revision (:revision after) :high-id (:high-id after)
                            :api 'datalevin.core/fill-db}) "\n"))
        (println "TRANSACTIONAL-JOB-CANONICAL-ADMITTED" facts (:revision after)))
      (finally (d/close-db initial)))))

(defn verify []
  (let [forms (edn/read-string (slurp (str source "/replayed-queries.edn")))
        jvm (edn/read-string (slurp (str source "/replayed-jvm.edn")))
        expected-revision (some-> (System/getenv "DATALEVIN_JOB_EXPECTED_REVISION") parse-long)
        conn (d/get-conn dbpath)]
    (try
      (assert (= 113 (count forms) (count jvm)))
      (with-open [out (io/writer (str root "/transactional-rows.ednl"))]
        (d/with-db conn
          (fn [db]
            (assert (d/db? db))
            (let [revision (:revision db)
                  persisted (d/count-datoms db nil nil nil)]
              (assert (pos? revision))
              (when expected-revision (assert (= expected-revision revision)))
              (assert (= facts persisted))
              (spit (str root "/reopened-stats.edn")
                    (str (pr-str {:facts persisted :revision revision :high-id (:high-id db)}) "\n")))
            (doseq [[name form] forms]
              (let [start (System/nanoTime)
                    rows (d/q form db)
                    milliseconds (/ (- (System/nanoTime) start) 1e6)
                    expected (get jvm name)
                    equal? (= expected rows)]
                (binding [*out* out]
                  (prn {:name name :rows rows :milliseconds milliseconds :matches? equal?}))
                (.flush out)
                (when-not equal?
                  (throw (ex-info "Transactional JOB parity mismatch"
                                  {:query name :expected expected :actual rows}))))))))
      (println "TRANSACTIONAL-JOB-VERIFIED" (count forms))
      (finally (d/close conn)))))

(case (System/getenv "DATALEVIN_TRANSACTIONAL_JOB_PHASE")
  "seed" (seed)
  "seed-canonical" (seed-canonical)
  "verify" (verify))
