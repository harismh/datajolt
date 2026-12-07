(require '[clojure.edn :as edn] '[datalevin.core :as d])

(defn eval-selected [ns-name path names]
  (create-ns ns-name)
  (binding [*ns* (the-ns ns-name)]
    (refer 'clojure.core)
    (alias 'd 'datalevin.core)
    (when (= ns-name 'openrulebench.datalevin)
      (alias 'data 'openrulebench.data))
    (with-open [reader (java.io.PushbackReader. (clojure.java.io/reader path))]
      (loop [loaded #{}]
        (let [form (read {:eof :loader/eof} reader)]
          (if (= :loader/eof form)
            (assert (= names loaded) (str "Missing original definitions " names))
            (if (and (seq? form) (#{'def 'defn} (first form)) (names (second form)))
              (do (eval form) (recur (conj loaded (second form))))
              (recur loaded))))))))

(let [source (System/getenv "ORB_ORIGINAL_SOURCE")]
  (eval-selected 'openrulebench.data (str source "/data.clj")
                 '#{edges->datoms sg->datoms join1->datoms})
  (eval-selected 'openrulebench.datalevin (str source "/datalevin.clj")
                 '#{tc-schema sg-schema join1-schema db-opts create-benchmark-conn
                    create-tc-db create-sg-db create-join1-db}))

(let [cases (edn/read-string (slurp (System/getenv "ORB_JVM_FACTS")))
      results (mapv
                (fn [{:keys [spec family data facts sha256]}]
                  (let [opener (ns-resolve 'openrulebench.datalevin
                                          (case family :tc 'create-tc-db :sg 'create-sg-db
                                                       :join1 'create-join1-db))]
                    (with-open [conn (opener data)]
                      (let [db (d/db conn)
                            actual (set (map (juxt :e :a :v) (d/datoms db :eav)))]
                        (d/analyze db)
                        (assert (= (count facts) (d/count-datoms db nil nil nil)) spec)
                        (assert (= facts actual) spec)
                        {:spec spec :facts (count actual) :jvm-input-sha256 sha256}))))
                cases)]
  (assert (= 21 (count results)))
  (spit (System/getenv "ORB_JOLT_OBSERVED") (pr-str results))
  (println "ORB-JOLT-LOADER-OK" (count results)))
