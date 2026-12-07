(require '[clojure.edn :as edn]
         '[clojure.java.io :as io]
         '[datalevin.core :as d]
         '[datalevin.jolt.columns :as bulk])

(defn time-pass [db queries expected output]
  (spit output "query,elapsed_ms,rows\n")
  (doseq [[id q] queries]
    (let [start (System/nanoTime)
          actual (d/q q db)
          ms (/ (double (- (System/nanoTime) start)) 1000000.0)]
      (when-not (= (get expected id) actual)
        (throw (ex-info "Full JOB rows differ" {:id id :expected (get expected id) :actual actual})))
      (spit output (str id "," ms "," (count actual) "\n") :append true)
      (println "PARITY-MATCH" id ms))))

(let [[path corpus oracle output & options] *command-line-args*
      queries (edn/read-string (slurp corpus))
      expected (edn/read-string (slurp oracle))
      series? (= "--series" (first options))
      ids (set (map symbol (if series? (rest options) options)))
      files (if series? (mapv #(str output "-" % ".csv") ["warm" "1" "2"]) [output])]
  (when-not (and (= 113 (count queries) (count expected))
                 (= (set (map first queries)) (set (keys expected)))
                 (every? (set (keys expected)) ids))
    (throw (ex-info "Unexpected JOB manifest or selection" {})))
  (doseq [file files]
    (when (.exists (io/file file))
      (throw (ex-info "Timing output already exists" {:path file}))))
  (with-open [db (bulk/open-db path)]
    (doseq [file files]
      (println "PASS" file)
      (time-pass db (filter #(or (empty? ids) (ids (first %))) queries) expected file))))
