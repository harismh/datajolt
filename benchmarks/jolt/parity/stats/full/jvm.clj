(ns stats-jvm
  (:refer-clojure :exclude [run!])
  (:require [clojure.java.io :as io]
            [datalevin.core :as d]
            [datalevin.query :as query]
            [datalevin.query.cache :as cache]
            [datalevin.query.execute :as execute]
            [datalevin.util :as util]
            [jsonista.core :as json])
  (:import [com.sun.jna NativeLibrary]
           [datalevin.utl LRUCache]
           [java.io PushbackReader]))

(defn load! [source data db-path sha]
  ;; The original file invokes its CLI at top level. Load its namespace and
  ;; function definitions so loading and reopened queries can be timed separately.
  (binding [*ns* *ns*]
    (with-open [r (PushbackReader. (io/reader source))]
      (doseq [form (take-while #(#{'ns 'defn-} (first %))
                               (repeatedly #(read {:eof nil} r)))]
        (eval form))))
  (let [original #(or (ns-resolve 'datalevin-stats-ceb.verify %)
                      (throw (ex-info "Missing original verifier function" {:name %})))
        tables ((original 'read-json) data "tables.json")
        schema ((original 'schema) tables)]
    (with-open [c (d/create-conn db-path schema {:background-sampling? false})]
      ((original 'load-tables!) c data tables))
    (println "STATS-IMPORTED" sha (reduce + (map #(get % "rows") (vals tables))))))

(defn verify-store! [db-path metadata sha]
  (let [source (json/read-value (slurp metadata))]
    (with-open [conn (d/get-conn db-path nil {:background-sampling? false})]
      (let [db (d/db conn)]
        (doseq [[table info] (get source "tables") [column expected] (get info "by_column")]
          (let [attr (keyword table column)
                actual (d/count-datoms db nil attr nil)]
            (when-not (= actual expected)
              (throw (ex-info "Source column count differs from reopened storage"
                              {:attribute attr :actual actual :expected expected})))))))
    (println "STATS-STORED-FACTS" sha (get source "facts"))))

(defn run! [db-path workload output sha]
  (with-open [c (d/get-conn db-path nil {:background-sampling? false})]
    (let [db (d/db c)
          memory (NativeLibrary/getInstance (System/getenv "STATS_RSS_LIBRARY"))
          rss (.getFunction memory "stats_resident_bytes")
          peak (.getFunction memory "stats_rss_highwater_bytes")
          empty-args (object-array 0)]
      (binding [query/*cache?* false cache/*cache?* false util/*reservoir-sampling-seed* 396]
        (stats-series/capture!
          workload output sha
          (fn [] (.clear ^LRUCache cache/*query-cache*) (.clear ^LRUCache query/*plan-cache*))
          (fn [form] (execute/count-plan* (cache/parsed-q form) [db]))
          #(.invokeLong rss empty-args) #(.invokeLong peak empty-args))))))
