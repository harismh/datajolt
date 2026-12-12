;; Regenerate expected.edn from a compiled Datalevin checkout.
(require '[clojure.edn :as edn]
         '[clojure.string :as str]
         '[datalevin.core :as d]
         '[datalevin.parser :as p])

(def fixtures (edn/read-string (slurp "fixtures.edn")))
(def fixture (:fixture fixtures))
(def nullable-fixture (:nullable-fixture fixtures))

(defn check [ok label detail]
  (when-not ok (throw (ex-info label {:detail detail}))))

(defn join-control [db query]
  ;; Keep 2a's seven original WHERE clauses and change just the projection.
  (let [probe (assoc (p/query->map query) :find '[?t.title])
        rows (d/q probe db)]
    (check (= #{["Alpha"] ["Zulu"]} rows) "2a join control failed" rows)
    rows))

(defn shape-controls [db]
  ;; Public return conventions beyond the relational find used by the JOB corpus.
  ;; Each query uses the same title bindings, including both Unicode witnesses.
  [(d/q '[:find (min ?s) :where [?e :title/title ?s] [(> ?e 29)]] db)
   (d/q '[:find [(min ?s) (min ?e)] :where [?e :title/title ?s] [(> ?e 29)]] db)
   (d/q '[:find (min ?s) . :where [?e :title/title ?s] [(> ?e 29)]] db)
   (d/q '[:find [(min ?s) ...] :where [?e :title/title ?s] [(> ?e 29)]] db)
   (d/q '[:find [(min ?v) ...] :in $ ?v :where [?e :title/title "Alpha"]] db nil)
   (d/q '[:find (min ?v) . :in $ ?v :where [?e :title/title "Alpha"]] db false)])

;; Loading definitions resolves reader aliases and exposes the benchmark's own
;; sorted query registry without invoking the dataset importer.
(require 'datalevin-bench.core)

(defn all-results [db items]
  (into {} (map (fn [[id query]] [id (d/q query db)]) items)))

(let [[corpus dir nullable-dir] *command-line-args*
      value #(var-get (ns-resolve 'datalevin-bench.core %))
      schema (value 'schema)
      items (mapv (fn [id] [id (value id)]) (value 'queries))]
  (check (= 113 (count items)) "Unexpected benchmark size" (count items))
  (with-open [conn (d/get-conn dir schema)]
    (let [empty-db (d/db conn)
          empty-rows (all-results empty-db items)
          empty-shapes (shape-controls empty-db)]
      (d/transact! conn fixture)
      (let [db (d/db conn)
            populated (all-results db items)]
        (join-control db (value 'q-2a))
        (doseq [[id expected] '{q-2a [["Alpha"]], q-16a [["Ada" "Alpha"]],
                               q-13a [["2001" "2.0" "Alpha"]], q-17e [["Ben"]],
                               q-2b [["𐀀"]], q-32a [["sequel" "𐀀" "𐀀"]]}]
          (check (= expected (get populated id)) "JVM fixture mismatch" [id populated]))
        (println "JVM-MIN-EMPTY-COUNT" (count (filter (comp empty? val) empty-rows))
                 "OF" (count empty-rows))
        (println "JVM-RESULT-POPULATED-NONEMPTY" (count (filter (comp seq val) populated))
                 "OF" (count populated) "IDS" (pr-str (sort (keys (into {} (filter (comp seq val) populated))))))
        (println "JVM-KNOWN-YEAR" (pr-str (get populated 'q-1a)))
        (println "JVM-NULLABLE-EMPTY" (pr-str (select-keys empty-rows '[q-1a q-1b q-1c q-1d])))
        (println "JVM-NULLABLE-POPULATED" (pr-str (select-keys populated '[q-1a q-1b q-1c q-1d])))
        (let [q1a (value 'q-1a)
              nullable-all-null (do
                                  (with-open [null-conn (d/get-conn nullable-dir schema)]
                                    (d/transact! null-conn nullable-fixture))
                                  (with-open [null-conn (d/get-conn nullable-dir schema)]
                                    (d/q q1a (d/db null-conn))))]
          (println "JVM-NULLABLE-Q1A-ALL-NULL" (pr-str nullable-all-null))
          ;; Keep one query per line so a change to a single form is visible.
          (spit corpus
                (str "{:items [\n  " (str/join "\n  " (map pr-str items)) "]\n"
                     " :schema " (pr-str (into (sorted-map) schema)) "\n"
                     " :empty " (pr-str (into (sorted-map) empty-rows)) "\n"
                     " :populated " (pr-str (into (sorted-map) populated)) "\n"
                     " :empty-shapes " (pr-str empty-shapes) "\n"
                     " :populated-shapes " (pr-str (shape-controls db)) "\n"
                     " :nullable-all-null " (pr-str nullable-all-null) "}\n")))))))
