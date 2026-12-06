(require '[clojure.edn :as edn] '[datalevin.core :as d] '[clojure.java.io :as io] '[clojure.string :as str])

(defn import-stats-forms! [path]
  (let [selected '#{schema row-datoms load-tables!}]
    (with-open [reader (java.io.PushbackReader. (io/reader path))]
      (loop [loaded #{}]
        (let [form (read {:eof :loader/eof} reader)]
          (if (= :loader/eof form)
            (assert (= selected loaded))
            (if (and (seq? form) (= 'defn- (first form)) (selected (second form)))
              (do (eval form) (recur (conj loaded (second form))))
              (recur loaded))))))))

(import-stats-forms! (System/getenv "STATS_ORIGINAL_VERIFY"))

(let [root (System/getenv "STATS_PREPARED")
      path (System/getenv "STATS_TRANSACTIONAL_DB")
      tables (edn/read-string (slurp (System/getenv "STATS_TABLES_EDN")))
      expected (into (sorted-map) (map (fn [[table meta]] [table (get meta "rows")])) tables)
      read-counts (fn [db]
                    (into (sorted-map)
                          (map (fn [table] [table (d/count-datoms db nil (keyword table "Id") nil)]))
                          (keys tables)))]
  (with-open [conn (d/create-conn path (schema tables) {:background-sampling? false})]
    (load-tables! conn root tables)
    (assert (= expected (read-counts @conn)))
    (println "STATS-TRANSACTIONAL-LOADED" expected (d/count-datoms @conn nil nil nil)))
  (with-open [conn (d/get-conn path)]
    (let [db @conn
          rows (read-counts db)]
      (assert (= expected rows))
      (spit (System/getenv "STATS_TRANSACTIONAL_RESULT")
            (pr-str {:row-counts rows :facts (d/count-datoms db nil nil nil)}))))
  (println "STATS-TRANSACTIONAL-REOPEN-OK"))
