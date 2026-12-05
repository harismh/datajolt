(ns job-probe
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]
            [datalevin.parser :as p]))

(defn check [ok label detail]
  (when-not ok (throw (ex-info label {:detail detail}))))

;; Use record fields and tags so JVM and Jolt host classes never enter the oracle.
;; Recursion stops at Constant, preserving nested predicate expressions as data.
(defn node [n]
  (condp instance? n
    datalevin.parser.DefaultSrc [:default-src]
    datalevin.parser.SrcVar [:src (:symbol n)]
    datalevin.parser.Variable [:var (:symbol n)]
    datalevin.parser.PlainSymbol [:symbol (:symbol n)]
    datalevin.parser.Constant [:const (:value n)]
    datalevin.parser.Placeholder [:placeholder]
    datalevin.parser.BindScalar [:scalar-binding (node (:variable n))]
    datalevin.parser.FindRel [:relation (mapv node (:elements n))]
    datalevin.parser.Aggregate [:aggregate (node (:fn n)) (mapv node (:args n))]
    datalevin.parser.Pattern [:pattern (node (:source n)) (mapv node (:pattern n))]
    datalevin.parser.Predicate [:predicate (node (:fn n)) (mapv node (:args n))]
    datalevin.parser.Function [:function (node (:fn n)) (mapv node (:args n)) (node (:binding n))]
    (throw (ex-info "Unexpected JOB parser node" {:node n}))))

(defn structure [query]
  (let [{:keys [qfind qin qwhere]} (p/parse-query query)]
    [(node qfind) (mapv node qin) (mapv node qwhere)]))

(def min-cases
  ;; These original forms reached projection with the previous native executor.
  '#{q-13a q-13d q-16a q-16b q-16c q-16d q-17e q-2a q-2b q-2c q-2d
     q-32a q-32b q-8c q-8d})

(def fixture
  ;; Cross the values so separate minima can come from different joined rows.
  [{:db/id 1 :company-name/country-code "[de]"}
   {:db/id 2 :keyword/keyword "character-name-in-title"}
   {:db/id 3 :title/title "Zulu" :title/kind 12 :title/episode-nr 71}
   {:db/id 4 :title/title "Alpha" :title/kind 12 :title/episode-nr 55}
   {:db/id 5 :movie-companies/company 1 :movie-companies/movie 3 :movie-companies/company-type 10}
   {:db/id 6 :movie-companies/company 1 :movie-companies/movie 4 :movie-companies/company-type 10}
   {:db/id 7 :movie-keyword/movie 3 :movie-keyword/keyword 2}
   {:db/id 8 :movie-keyword/movie 4 :movie-keyword/keyword 2}
   {:db/id 9 :company-name/country-code "[us]" :company-name/name "US Co"}
   {:db/id 10 :company-type/kind "production companies"}
   {:db/id 11 :role-type/role "writer"}
   {:db/id 12 :kind-type/kind "movie"}
   {:db/id 13 :info-type/info "rating"}
   {:db/id 14 :info-type/info "release dates"}
   {:db/id 15 :movie-companies/company 9 :movie-companies/movie 3 :movie-companies/company-type 10}
   {:db/id 16 :movie-companies/company 9 :movie-companies/movie 4 :movie-companies/company-type 10}
   {:db/id 17 :name/name "Mae"}
   {:db/id 18 :name/name "Ben"}
   {:db/id 19 :aka-name/person 17 :aka-name/name "Ada"}
   {:db/id 20 :aka-name/person 18 :aka-name/name "Zed"}
   {:db/id 21 :cast-info/movie 3 :cast-info/person 17 :cast-info/role 11}
   {:db/id 22 :cast-info/movie 4 :cast-info/person 18 :cast-info/role 11}
   {:db/id 23 :movie-info/movie 3 :movie-info/info-type 14 :movie-info/info "2001"}
   {:db/id 24 :movie-info/movie 4 :movie-info/info-type 14 :movie-info/info "2010"}
   {:db/id 25 :movie-info-idx/movie 3 :movie-info-idx/info-type 13 :movie-info-idx/info "9.1"}
   {:db/id 26 :movie-info-idx/movie 4 :movie-info-idx/info-type 13 :movie-info-idx/info "2.0"}
   {:db/id 27 :link-type/link "sequel"}
   {:db/id 28 :movie-link/movie 3 :movie-link/linked-movie 4 :movie-link/link-type 27}
   {:db/id 29 :movie-link/movie 4 :movie-link/linked-movie 3 :movie-link/link-type 27}
   ;; 2b and 32a isolate the UTF-16/UTF-8 ordering boundary in original queries.
   {:db/id 30 :company-name/country-code "[nl]"}
   {:db/id 31 :title/title "\ue000"}
   {:db/id 32 :title/title "𐀀"}
   {:db/id 33 :movie-companies/company 30 :movie-companies/movie 31}
   {:db/id 34 :movie-companies/company 30 :movie-companies/movie 32}
   {:db/id 35 :movie-keyword/movie 31 :movie-keyword/keyword 2}
   {:db/id 36 :movie-keyword/movie 32 :movie-keyword/keyword 2}
   {:db/id 37 :keyword/keyword "10,000-mile-club"}
   {:db/id 38 :movie-keyword/movie 31 :movie-keyword/keyword 37}
   {:db/id 39 :movie-keyword/movie 32 :movie-keyword/keyword 37}
   {:db/id 40 :movie-link/movie 31 :movie-link/linked-movie 32 :movie-link/link-type 27}
   {:db/id 41 :movie-link/movie 32 :movie-link/linked-movie 31 :movie-link/link-type 27}])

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

(defn match-rows [id expected actual]
  ;; Datalevin has multiple relation implementations. Compare the public row
  ;; sequence and each projected value, including a zero-row relation.
  (check (= expected actual) "JVM/Jolt original JOB rows differ"
         {:query id :expected expected :actual actual}))

(defn jolt-check [corpus dir]
  (let [{:keys [items schema empty populated empty-shapes populated-shapes]} (edn/read-string (slurp corpus))]
    (check (= 113 (count items) (count (distinct (map first items)))) "Unexpected corpus" (count items))
    (doseq [[id query reference] items]
      (let [observed (structure query)]
        (check (= reference observed) "JVM/Jolt parsed structure differs" id)))
    (println "PARSED-MATCH" (count items))
    (let [clauses (mapcat #(nth (nth % 2) 2) items)
          projections (mapcat #(second (first (nth % 2))) items)]
      (println "CLAUSES" (pr-str (frequencies (map first clauses))))
      (println "PROJECTIONS" (pr-str (frequencies (map #(second (second %)) projections)))))
    (check (= min-cases (set (keys empty)) (set (keys populated))) "Incomplete JVM oracles" nil)
    (with-open [conn (d/get-conn dir schema)]
      (let [db (d/db conn)]
        (match-rows :empty-shapes empty-shapes (shape-controls db))
        (doseq [[id q] items :when (min-cases id)]
          (match-rows id (get empty id) (d/q q db))))
      (d/transact! conn fixture))
    ;; Exercise the real reader and query path on a freshly reopened database.
    (with-open [conn (d/get-conn dir schema)]
      (let [db (d/db conn)
            q2a (second (first (filter #(= 'q-2a (first %)) items)))
            control (join-control db q2a)
            run (fn [[id q]]
                  (if (min-cases id)
                    (do (match-rows id (get populated id) (d/q q db)) :matched)
                    (try (d/q q db) :unexpected-success
                         (catch Exception e (ex-message e)))))
            outcomes (frequencies (map run items))]
        (match-rows :populated-shapes populated-shapes (shape-controls db))
        (println "EMPTY-SHAPES" (pr-str empty-shapes) "POPULATED-SHAPES" (pr-str populated-shapes))
        (println "FIXTURE" (count fixture) "ENTITIES" (d/count-datoms db nil nil nil) "FACTS")
        (println "2A-JOIN-CONTROL" (pr-str (vec (sort (map first control)))))
        (println "EXECUTOR-OUTCOMES" (pr-str outcomes))
        (println "MATCHED-EMPTY" (count empty) "MATCHED-POPULATED" (count populated)
                 "NONEMPTY" (count (filter seq (vals populated))))
        (check (= {:matched 15 "Unsupported Jolt query predicate" 98} outcomes)
               "Unexpected execution outcome on JOB fixture" outcomes)
        (println "JOB-CHECK-PASSED" (count items))))))
