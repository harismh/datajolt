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

(def fixture
  ;; Cross the values so separate minima can come from different joined rows.
  [{:db/id 1 :company-name/country-code "[de]"}
   {:db/id 2 :keyword/keyword "character-name-in-title"}
   {:db/id 3 :title/title "Zulu" :title/kind 12 :title/episode-nr 71 :title/production-year 2012}
   {:db/id 4 :title/title "Alpha" :title/kind 12 :title/episode-nr 55 :title/production-year 2008}
   {:db/id 5 :movie-companies/company 1 :movie-companies/movie 3 :movie-companies/company-type 10 :movie-companies/note "(co-production)"}
   {:db/id 6 :movie-companies/company 1 :movie-companies/movie 4 :movie-companies/company-type 10 :movie-companies/note "presents (worldwide)"}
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
   {:db/id 41 :movie-link/movie 32 :movie-link/linked-movie 31 :movie-link/link-type 27}
   ;; Query 1 supplies known-year, missing-year, LIKE/OR and SQL-null witnesses.
   {:db/id 42 :info-type/info "top 250 rank"}
   {:db/id 43 :info-type/info "bottom 10 rank"}
   {:db/id 44 :movie-info-idx/movie 3 :movie-info-idx/info-type 42 :movie-info-idx/info "1"}
   {:db/id 45 :movie-info-idx/movie 4 :movie-info-idx/info-type 42 :movie-info-idx/info "2"}
   {:db/id 46 :movie-info-idx/movie 4 :movie-info-idx/info-type 43 :movie-info-idx/info "3"}
   {:db/id 47 :title/title "Missing Year"}
   {:db/id 48 :movie-companies/movie 47 :movie-companies/company 1 :movie-companies/company-type 10 :movie-companies/note "presents"}
   {:db/id 49 :movie-info-idx/movie 47 :movie-info-idx/info-type 42 :movie-info-idx/info "4"}
   ;; Nested OR/AND/LIKE plus membership on connected cast/link/info witnesses.
   {:db/id 50 :info-type/info "mini biography"}
   {:db/id 51 :link-type/link "features"}
   {:db/id 52 :link-type/link "references"}
   {:db/id 53 :name/name "Beatrice" :name/name-pcode-cf "D000" :name/gender "f"}
   {:db/id 54 :aka-name/person 53 :aka-name/name "Berta"}
   {:db/id 55 :person-info/person 53 :person-info/note "Volker Boehm" :person-info/info "Biography" :person-info/info-type 50}
   {:db/id 56 :title/title "Birdemic Feature" :title/production-year 1982}
   {:db/id 57 :cast-info/person 53 :cast-info/movie 56}
   {:db/id 58 :movie-link/movie 56 :movie-link/linked-movie 56 :movie-link/link-type 51}
   {:db/id 59 :name/name "Ada Belle" :name/name-pcode-cf "A000" :name/gender "f"}
   {:db/id 60 :aka-name/person 59 :aka-name/name "Ada"}
   {:db/id 61 :person-info/person 59 :person-info/note "memo" :person-info/info "Biography A" :person-info/info-type 50}
   {:db/id 62 :cast-info/person 59 :cast-info/movie 56}
   {:db/id 63 :movie-link/movie 56 :movie-link/linked-movie 56 :movie-link/link-type 52}
   ;; A missing-note company row for original missing? queries.
   {:db/id 64 :company-name/country-code "[jp]" :company-name/name "Warner Film"}
   {:db/id 65 :link-type/link "follows"}
   {:db/id 66 :movie-companies/company 64 :movie-companies/movie 56 :movie-companies/company-type 10}
   {:db/id 67 :movie-keyword/movie 56 :movie-keyword/keyword 2}
   {:db/id 68 :movie-link/movie 56 :movie-link/linked-movie 56 :movie-link/link-type 65}
   ;; A missing-note, nested-OR, exact-year and LIKE title for original q-11a/b.
   {:db/id 70 :title/title "Money Follows" :title/production-year 1998}
   {:db/id 71 :movie-companies/company 64 :movie-companies/movie 70 :movie-companies/company-type 10}
   {:db/id 72 :keyword/keyword "sequel"}
   {:db/id 73 :movie-keyword/movie 70 :movie-keyword/keyword 72}
   {:db/id 74 :movie-link/movie 70 :movie-link/linked-movie 70 :movie-link/link-type 65}
   {:db/id 75 :movie-info/movie 70 :movie-info/info-type 14 :movie-info/info "Germany"}])


(def nullable-fixture
  [{:db/id 101 :company-type/kind "production companies"}
   {:db/id 102 :info-type/info "top 250 rank"}
   {:db/id 103 :movie-companies/note "(co-production)" :movie-companies/company-type 101 :movie-companies/movie 104}
   {:db/id 104 :title/title "Only Null Year"}
   {:db/id 105 :movie-info-idx/movie 104 :movie-info-idx/info-type 102 :movie-info-idx/info "1"}])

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

(defn jolt-check [corpus dir nullable-dir]
  (let [{:keys [items schema empty populated empty-shapes populated-shapes nullable-all-null]}
        (edn/read-string (slurp corpus))
        ids (set (map first items))]
    (check (= 113 (count items) (count ids)) "Unexpected corpus" (count items))
    (check (= ids (set (keys empty)) (set (keys populated))) "Incomplete JVM oracle" nil)
    (doseq [[id query reference] items]
      (check (= reference (structure query)) "JVM/Jolt parsed structure differs" id))
    (println "PARSED-MATCH" (count items))
    (let [clauses (mapcat #(nth (nth % 2) 2) items)
          projections (mapcat #(second (first (nth % 2))) items)]
      (println "CLAUSES" (pr-str (frequencies (map first clauses))))
      (println "PROJECTIONS" (pr-str (frequencies (map #(second (second %)) projections)))))
    (with-open [conn (d/get-conn dir schema)]
      (let [db (d/db conn)]
        (match-rows :empty-shapes empty-shapes (shape-controls db))
        (doseq [[id query] items]
          (match-rows [:empty id] (get empty id) (d/q query db))))
      (d/transact! conn fixture))
    ;; Every query runs on the real, freshly reopened public Datalevin API.
    (with-open [conn (d/get-conn dir schema)]
      (let [db (d/db conn)
            q2a (second (first (filter #(= 'q-2a (first %)) items)))
            control (join-control db q2a)
            populated-count (count (filter seq (vals populated)))]
        (match-rows :populated-shapes populated-shapes (shape-controls db))
        (doseq [[id query] items]
          (match-rows [:populated id] (get populated id) (d/q query db)))
        (println "EMPTY-SHAPES" (pr-str empty-shapes) "POPULATED-SHAPES" (pr-str populated-shapes))
        (println "FIXTURE" (count fixture) "ENTITIES" (d/count-datoms db nil nil nil) "FACTS")
        (println "2A-JOIN-CONTROL" (pr-str (vec (sort (map first control)))))
        (println "ORACLE-QUERY-COUNTS" (count items) "EMPTY" (count empty)
                 "POPULATED-NONEMPTY" populated-count)
        (println "NULLABLE-Q1A-KNOWN" (pr-str (get populated 'q-1a))))
    (with-open [conn (d/get-conn nullable-dir schema)]
      (d/transact! conn nullable-fixture))
    (with-open [conn (d/get-conn nullable-dir schema)]
      (let [q1a (second (first (filter #(= 'q-1a (first %)) items)))
            actual (d/q q1a (d/db conn))]
        (match-rows :nullable-all-null nullable-all-null actual)
        (println "NULLABLE-Q1A-ALL-NULL" (pr-str actual))))
    (println "JOB-CHECK-PASSED" (count items))))
)
