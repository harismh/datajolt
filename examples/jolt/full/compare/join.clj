(ns job-comparison
  (:require [clojure.edn :as edn] [clojure.java.io :as io] [clojure.string :as str]))

(def phases [:warm :retained-1 :retained-2])

(defn check! [ok message details]
  (when-not ok (throw (ex-info message details))))

(def jvm-seeds {:warm 397 :retained-1 397 :retained-2 396})

(defn load-capture [engine path oracle]
  (let [[header & records] (map edn/read-string (str/split-lines (slurp path)))
        by-key (group-by (fn [{:keys [phase query]}]
                           [phase (if (string? query) (symbol (str "q-" query)) query)])
                         records)]
    (check! (if (= engine :jolt)
              (and (= :jolt/job-capture-v1 (:format header)) (= 277878454 (:facts header))
                   (= phases (:phases header)) (= 113 (:queries header)))
              (and (= :metadata (:phase header))
                   (= "fc56446e29e0384e4ce5e373c29b6c524c263255" (:source-revision header))
                   (= {:result-cache false :plan-cache :clear-before-each-seeded-query}
                      (:cache-policy header))
                   (= 113 (:query-count header))))
            "Unexpected engine capture header" {:engine engine :path path})
    (check! (= (count records) (count by-key) (* 3 (count oracle)))
            "Missing or duplicate observations" {:path path :count (count records)})
    (into {}
          (for [phase phases [id expected] oracle]
            (let [r (first (get by-key [phase id]))]
              (check! (and r (integer? (:elapsed-ns r)) (pos? (:elapsed-ns r))
                           (or (= engine :jolt) (= (jvm-seeds phase) (:seed r)))
                           (contains? r :rows) (= expected (:rows r)))
                      "Missing, invalid or differing observation"
                      {:path path :phase phase :query id :expected expected :actual r})
              [[phase id] r])))))

(defn id-order [id]
  (let [[_ family letter] (re-matches #"q-([0-9]+)([a-z]+)" (name id))]
    [(parse-long family) letter]))

(defn engine-stats [capture id]
  (let [entries (mapv #(capture [% id]) phases)
        times (mapv :elapsed-ns entries)]
    {:rows (:rows (first entries)) :times times :mean (/ (+ (nth times 1) (nth times 2)) 2.0)}))

(defn combine [oracle jolt jvm]
  (for [id (sort-by id-order (keys oracle))]
    (let [j (engine-stats jolt id) v (engine-stats jvm id) delta (- (:mean v) (:mean j))]
      (check! (= (:rows j) (:rows v)) "Cross-runtime result mismatch" {:query id})
      {:query id :jolt j :jvm v :delta delta
       :winner (cond (pos? delta) "Jolt" (neg? delta) "JVM" :else "Tie")})))

(defn ms [digits ns] (format (str "%." digits "f") (/ ns 1.0e6)))
(defn csv-quote [x] (str "\"" (str/replace x "\"" "\"\"") "\""))

(defn csv-line [{:keys [query jolt jvm delta winner]}]
  (str/join "," (concat [(str query) (csv-quote (pr-str (:rows jolt))) (csv-quote (pr-str (:rows jvm)))]
                        (map #(ms 6 %) (:times jolt)) (map #(ms 6 %) (:times jvm))
                        [(ms 7 (:mean jolt)) (ms 7 (:mean jvm)) (ms 7 delta) winner])))

(defn display-rows [rows]
  (let [s (-> (pr-str rows) (str/replace "&" "&amp;") (str/replace "<" "&lt;")
              (str/replace ">" "&gt;") (str/replace "|" "&#124;"))]
    (str "<code>" s "</code>")))

(defn split-times [stats] (str/join " / " (map #(ms 2 %) (:times stats))))

(defn report-line [{:keys [query jolt jvm delta winner]}]
  (str "| " query " | " (display-rows (:rows jolt)) " | " (split-times jolt) " | "
       (split-times jvm) " | " winner " | " (ms 2 (abs delta)) " |"))

(defn summarize [rows]
  (doseq [engine [:jolt :jvm]]
    (let [stats (map engine rows)]
      (println engine :phase-seconds
               (mapv #(/ (reduce + (map (fn [s] (nth (:times s) %)) stats)) 1.0e9) (range 3))
               :retained-seconds (/ (reduce + (map :mean stats)) 1.0e9))))
  (println :wins (frequencies (map :winner rows)) :empty (count (filter #(empty? (get-in % [:jolt :rows])) rows)))
  (doseq [winner ["Jolt" "JVM"]]
    (println winner :largest-gaps-ms
             (mapv (fn [r] [(:query r) (ms 3 (abs (:delta r)))])
                   (take 5 (sort-by #(- (abs (:delta %))) (filter #(= winner (:winner %)) rows)))))))

(let [[jolt-file jvm-file oracle-file output-dir] *command-line-args*
      oracle (edn/read-string (slurp oracle-file))
      csv (io/file output-dir "comparison.csv")
      table (io/file output-dir "all-queries.md")]
  (check! (= 113 (count oracle)) "Unexpected frozen manifest" {:count (count oracle)})
  (check! (not (or (.exists csv) (.exists table))) "Use fresh report outputs" {:dir output-dir})
  (let [rows (vec (combine oracle (load-capture :jolt jolt-file oracle) (load-capture :jvm jvm-file oracle)))]
    (spit csv (str "query,jolt_rows_edn,jvm_rows_edn,jolt_warm_ms,jolt_1_ms,jolt_2_ms,jvm_warm_ms,jvm_397_ms,jvm_396_ms,jolt_retained_mean_ms,jvm_retained_mean_ms,jvm_minus_jolt_ms,faster\n"
                   (str/join "\n" (map csv-line rows)) "\n"))
    (spit table (str "# All 113 full IMDb queries\n\n"
                     "Times are milliseconds in first-pass / retained-1 / retained-2 order. JVM retained seeds are 397 and 396. The winner and gap use the arithmetic mean of the two retained measurements. Each displayed result matched on both engines in all three passes. An empty relation is shown as <code>()</code>. "
                     "[Separate values and full-precision timings](comparison.csv) · [Jolt raw observations](jolt-rows.ednl) · [JVM raw observations](jvm-rows.ednl)\n\n"
                     "| Query | Actual rows on both engines | Immutable Jolt (ms) | JVM (ms) | Faster | Gap (ms) |\n"
                     "|---|---|---:|---:|---|---:|\n"
                     (str/join "\n" (map report-line rows)) "\n"))
    (summarize rows)))
