(ns ldbc-sf1-public
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [datalevin.core :as d]
            [ldbc-snb-bench.queries.interactive :as ic]
            [ldbc-snb-bench.queries.short :as is]))

(defn verify! [dir ids capture]
  (let [{:keys [cases]} (edn/read-string (slurp "typed-jvm.edn"))
        definitions (into {} (map (fn [item] [(keyword (str/lower-case (:name item))) item]))
                          (concat ic/all-queries is/all-queries))
        oracle (into {} (map edn/read-string) (str/split-lines (slurp "sf1-exact-fc56446e.ednl")))]
    (with-open [conn (d/get-conn dir)]
      (d/with-db conn
        (fn [db]
          (doseq [id ids]
            (let [{:keys [query inputs]} (or (first (filter #(= id (:id %)) cases))
                                             (throw (ex-info "Unknown LDBC case" {:id id})))
                  definition (get definitions id)
                  _ (assert (= query (:query definition)) (str "Benchmark query form mismatch " id))
                  _ (when-let [rules (:rules definition)]
                      (assert (= rules (first inputs)) (str "Benchmark rule program mismatch " id)))
                  expected (get oracle (str/upper-case (name id)))
                  before (System/nanoTime)
                  actual (vec (apply d/q (:query definition) db inputs))
                  elapsed (/ (- (System/nanoTime) before) 1e6)
                  report {:id id :revision (:revision db) :count (count actual)
                          :expected-count (count expected) :matched (= expected actual)
                          :milliseconds elapsed :rows actual}]
              (spit capture (str (pr-str report) "\n") :append true)
              (assert (:matched report) (str id " " (count actual) " returned, " (count expected) " expected"))
              (println "LDBC-SF1-ROWS-OK" id (count actual) elapsed))))))))
