(ns job-extract
  "Export the original JOB CSV mappings into a typed, big-endian EAV stream.

  This intentionally never calls Datalevin's database, transaction, importer or
  query functions. It uses only the upstream table mapping and ID validation
  functions, then writes the canonical fact bytes consumed by src/native/import.cpp."
  (:require [clojure.java.io :as io]
            [datalevin.constants :as c])
  (:import (java.io BufferedOutputStream DataOutputStream FileOutputStream)
           (java.nio.charset StandardCharsets)
           (java.util Date)))

(defn- check! [ok message data]
  (when-not ok (throw (ex-info message data))))

(defn- table-file [dataset table]
  (io/file dataset (str (.replace ^String table "-" "_") ".csv")))

(defn- validate-all! [dataset tables validate]
  (doseq [[[table base _] [_ next-base _]] (partition-all 2 1 tables)]
    (with-open [reader (io/reader (table-file dataset table))]
      (validate table base (or next-base c/emax) reader))))

(defn write-fact!
  "Write one persisted or imported JOB datom using the canonical big-endian format."
  [^DataOutputStream output attr-ids schema {:keys [e a v]}]
  (let [attribute-index (get attr-ids a)
        type (get-in schema [a :db/valueType])]
    (check! (and (integer? e) (<= 1 e Long/MAX_VALUE))
            "Invalid JOB entity id" {:entity e :attribute a})
    (check! (and (integer? attribute-index) (<= 0 attribute-index 255))
            "JOB schema has an unencodable attribute index" {:attribute a :index attribute-index})
    (.writeLong output (long e))
    (.writeByte output (int attribute-index))
    (case type
      :db.type/string
      (do
        (check! (string? v) "Expected a string JOB value" {:entity e :attribute a :value v})
        (let [bytes (.getBytes ^String v StandardCharsets/UTF_8)]
          (.writeInt output (alength bytes))
          (.write output bytes 0 (alength bytes))))
      :db.type/long
      (do
        (check! (integer? v) "Expected an integer JOB value" {:entity e :attribute a :value v})
        (.writeLong output (long v)))
      :db.type/ref
      (do
        (check! (and (integer? v) (<= 1 v Long/MAX_VALUE))
                "Expected a positive reference JOB value" {:entity e :attribute a :value v})
        (.writeLong output (long v)))
      (throw (ex-info "Unsupported type in upstream JOB schema"
                      {:entity e :attribute a :type type :value v})))))

(defn export! [dataset facts-path manifest-path]
  "Validate and stream all 21 original tables without constructing a database."
  (let [job-ns (the-ns 'datalevin-bench.core)
        tables (var-get (ns-resolve job-ns 'tables))
        validate (var-get (ns-resolve job-ns 'validate-ids!))
        schema (var-get (ns-resolve job-ns 'schema))
        attrs (vec (sort (keys schema)))
        attr-ids (zipmap attrs (range))
        facts-file (io/file facts-path)
        manifest-file (io/file manifest-path)
        total (volatile! 0)]
    (check! (= 21 (count tables)) "Unexpected upstream JOB table mapping count"
            {:tables (count tables)})
    (check! (= attrs (vec (sort (keys schema)))) "Unstable JOB attribute ordering" {})
    (check! (<= (count attrs) 256) "JOB schema exceeds byte attribute IDs" {:count (count attrs)})
    (check! (and (not (.exists facts-file)) (not (.exists manifest-file)))
            "Extraction outputs must be fresh" {:facts facts-path :manifest manifest-path})
    ;; The benchmark's own range validator must pass for every CSV before any
    ;; output fact bytes are written.
    (validate-all! dataset tables validate)
    (with-open [output (DataOutputStream.
                        (BufferedOutputStream. (FileOutputStream. facts-file false) 1048576))]
      (doseq [[table _ add-rows] tables]
        (let [n (volatile! 0)]
          (with-open [reader (io/reader (table-file dataset table))]
            (doseq [datom (add-rows reader)]
              (write-fact! output attr-ids schema datom)
              (vswap! n inc)))
          (vswap! total + @n)
          (println "TABLE" table "FACTS" @n))))
    (spit manifest-file (pr-str [attrs schema]))
    (println "ATTRIBUTES" (count attrs) "TOTAL-FACTS" @total "STREAM-BYTES" (.length facts-file))
    {:attributes (count attrs) :facts @total :bytes (.length facts-file)}))
