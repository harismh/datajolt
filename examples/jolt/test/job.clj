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

(def fixture-schema
  {:company-name/country-code {:db/valueType :db.type/string}
   :keyword/keyword {:db/valueType :db.type/string}
   :title/title {:db/valueType :db.type/string}
   :movie-companies/company {:db/valueType :db.type/ref}
   :movie-companies/movie {:db/valueType :db.type/ref}
   :movie-keyword/movie {:db/valueType :db.type/ref}
   :movie-keyword/keyword {:db/valueType :db.type/ref}})

(def fixture
  [{:db/id 1 :company-name/country-code "[de]"}
   {:db/id 2 :keyword/keyword "character-name-in-title"}
   {:db/id 3 :title/title "Zulu"}
   {:db/id 4 :title/title "Alpha"}
   {:db/id 5 :movie-companies/company 1 :movie-companies/movie 3}
   {:db/id 6 :movie-companies/company 1 :movie-companies/movie 4}
   {:db/id 7 :movie-keyword/movie 3 :movie-keyword/keyword 2}
   {:db/id 8 :movie-keyword/movie 4 :movie-keyword/keyword 2}])

(defn join-control [db query]
  ;; Keep 2a's seven original WHERE clauses and change just the projection.
  (let [probe (assoc (p/query->map query) :find '[?t.title])
        rows (d/q probe db)]
    (check (= #{["Alpha"] ["Zulu"]} rows) "2a join control failed" rows)
    rows))

(defn jolt-check [corpus dir]
  (let [items (edn/read-string (slurp corpus))]
    (check (= 113 (count items) (count (distinct (map first items)))) "Unexpected corpus" (count items))
    (doseq [[id query reference] items]
      (let [observed (structure query)]
        (check (= reference observed) "JVM/Jolt parsed structure differs" id)))
    (println "PARSED-MATCH" (count items))
    (let [clauses (mapcat #(nth (nth % 2) 2) items)
          projections (mapcat #(second (first (nth % 2))) items)]
      (println "CLAUSES" (pr-str (frequencies (map first clauses))))
      (println "PROJECTIONS" (pr-str (frequencies (map #(second (second %)) projections))))
      (check (every? #(some (fn [el] (= :aggregate (first el)))
                            (second (first (nth % 2)))) items)
             "Expected an aggregate in every named query" nil))
    (with-open [conn (d/get-conn dir fixture-schema)]
      (d/transact! conn fixture)
      (let [db (d/db conn)
            q2a (second (first (filter #(= 'q-2a (first %)) items)))
            control (join-control db q2a)
            outcomes (mapv (fn [[id q]]
                             [id (try (d/q q db) :ran
                                      (catch Exception e (ex-message e)))]) items)
            failures (frequencies (map second outcomes))
            original-2a (second (first (filter #(= 'q-2a (first %)) outcomes)))]
        (println "2A-JOIN-CONTROL" (pr-str (vec (sort (map first control)))))
        (println "2A-ORIGINAL" original-2a)
        (println "EXECUTOR-OUTCOMES" (pr-str failures))
        (println "REACHED-PROJECTION"
                 (pr-str (mapv first (filter #(= "Unsupported Jolt query projection" (second %))
                                             outcomes))))
        (check (every? #{"Unsupported Jolt query predicate" "Unsupported Jolt query projection"
                         "Unsupported Jolt query clause"} (keys failures))
               "Unexpected execution outcome on JOB fixture" failures)
        (println "JOB-CHECK-PASSED" (count outcomes))))))
