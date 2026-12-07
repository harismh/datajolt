(require '[datalevin.core :as d] '[ldbc-snb-bench.core :as b]
         '[ldbc-snb-bench.queries.interactive :as ic] '[ldbc-snb-bench.queries.short :as is])
(defn pack [x]
  (cond (nil? x) nil
        (.isArray (class x)) (mapv pack x)
        (map? x) (into {} (map (fn [[k v]] [(pack k) (pack v)])) x)
        (set? x) (into #{} (map pack) x)
        (sequential? x) (mapv pack x)
        :else x))
(let [[dir out] *command-line-args*]
  (with-open [conn (d/get-conn dir)]
    (doseq [q (concat ic/all-queries is/all-queries)]
      (let [id (keyword (clojure.string/lower-case (:name q)))
            result (pack (:rows (b/run-query (d/db conn) q (b/sample-params id))))]
        (spit out (str (pr-str [(:name q) result]) "\n") :append true)
        (println "JVM-EXACT-TYPED" id (count result))))))
