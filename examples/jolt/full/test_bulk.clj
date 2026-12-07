(ns bulk-test
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]
            [datalevin.jolt.columns :as bulk]))

(defn verify! [label expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Bulk fixture mismatch" {:label label :expected expected :actual actual}))))

(defn rejects! [label part f]
  (let [message (try (f) nil (catch Exception e (ex-message e)))]
    (verify! label true (boolean (and message (.contains message part))))))

;; A has x=y and B has y=z after renaming their three disjoint ID domains.
;; The wrong C edges rotate z to a different x. A semijoin on each one-variable
;; domain cannot discard any of those candidates, yet there is no full witness.
(def false-cycle-where
  '[[?a :a/x ?x] [?a :a/y ?y] [?a :a/name ?name]
    [?b :b/y ?y] [?b :b/z ?z]
    [?c :c/z ?z] [?c :c/x ?x] [?c :c/case "cycle"]])

(def cases
  [[:no-joint-witness
    {:find '[(min ?name)] :where false-cycle-where}
    '()]
   [:disconnected-from-unsatisfiable-cycle
    {:find '[(min ?title)]
     :where (into '[[?p :part/title ?title]] false-cycle-where)}
    '()]
   [:cycle-witness-and-independent-minima
    '[:find (min ?name) (min ?n) (min ?z)
      :where [?a :a/x ?x] [?a :a/y ?y] [?a :a/name ?name] [?a :a/n ?n]
             [?b :b/y ?y] [?b :b/z ?z]
             [?c :c/z ?z] [?c :c/x ?x] [?c :c/case ?case]
             [(in ?case ["cycle" "extra"])]]
    '(["Able" -10 300])]
   [:acyclic-minima
    '[:find (min ?name) (min ?z)
      :where [?a :a/name ?name] [?a :a/y ?y] [?b :b/y ?y] [?b :b/z ?z]]
    '(["Aardvark" 300])]
   [:independent-components
    '[:find (min ?title) (min ?score)
      :where [?p :part/title ?title] [?q :part/score ?score]]
    '(["𐀀" -9223372036854775808])]
   [:empty-component
    '[:find (min ?title)
      :where [?p :part/title ?title] [?q :part/empty _]]
    '()]
   [:signed-numbers
    '[:find (min ?score) :where [?p :part/score ?score] [(<= -1 ?score 0)]]
    '([-1])]
   [:signed-maximum
    '[:find (min ?score) :where [?p :part/score ?score] [(> ?score 0)]]
    '([9223372036854775807])]
   [:reference-repeats-entity-id
    '[:find (min ?label) :where [?e :node/self ?e] [?e :node/name ?label]]
    '(["Zulu"])]
   [:reference-repeats-value
    '[:find (min ?label)
      :where [?e :node/self ?peer] [?e :node/peer ?peer] [?e :node/name ?label]]
    '(["Zulu"])]
   [:missing-and-default
    '[:find (min ?title) (min ?year)
      :where [?e :movie/title ?title]
             [(missing? $ ?e :movie/year)]
             [(get-else $ ?e :movie/year 7) ?year]]
    '(["Able" 7])]
   [:nullable-minima
    '[:find (min ?title) (datalevin-bench.core/sql-min ?year)
      :where [?e :movie/title ?title]
             [(get-else $ ?e :movie/year :datalevin-bench.core/sql-null) ?year]]
    '(["Able" 1995])]
   [:all-null
    '[:find (min ?title) (datalevin-bench.core/sql-min ?year)
      :where [?e :movie/title ?title]
             [(missing? $ ?e :movie/year)]
             [(get-else $ ?e :movie/year :datalevin-bench.core/sql-null) ?year]]
    '(["Able" nil])]
   [:optional-reference-join
    '[:find (min ?name)
      :where [?p :person/name ?name]
             [(get-else $ ?p :person/place 510) ?place]
             [?place :place/name "matched"]]
    '(["Able fallback"])]
   [:stored-reference-join
    '[:find (min ?name)
      :where [?p :person/name ?name]
             [(get-else $ ?p :person/place 511) ?place]
             [?place :place/name "matched"]]
    '(["Zulu stored"])]
   [:unicode-and-escaped-output
    '[:find (min ?text) :where [?p :text/payload ?text] [(like ?text "a%_")]]
    '(["a\u0000\n\"\\🧪"])]
   [:unicode-literal-segments
    '[:find (min ?e) :where [?e :text/payload ?s] [(like ?s "a%\n%🧪")]]
    '([70])]
   [:nonoverlapping-anchors
    '[:find (min ?e) :where [?e :node/name ?s] [(like ?s "Zu%Zulu")]]
    '()]
   [:escaped-percent-is-literal
    '[:find (min ?e) :where [?e :text/payload ?s] [(like ?s "%!%%")]]
    '()]
   [:trailing-escape-and-repeated-percent
    '[:find (min ?e) :where [?e :node/name ?s] [(like ?s "Z%%u%!")]]
    '([51])]
   [:string-membership-unicode-order
    '[:find (min ?title)
      :where [?p :part/title ?title]
             [(in ?title ["\ue000" "𐀀" "missing" "" "Zulu"])]]
    '(["𐀀"])]
   [:mixed-in-filter-fallback
    '[:find (min ?title)
      :where [?e :movie/title ?title]
             [(in ?title ["Zulu" nil false 7])]]
    '(["Zulu"])]
   [:mixed-not-in-fallback
    '[:find (min ?title)
      :where [?e :movie/title ?title]
             [(not-in ?title [nil false "Able"])]]
    '(["Bce"])]
   [:same-field-like-boolean-tree
    '[:find (min ?title)
      :where [?e :movie/title ?title]
             [(and (or (like ?title "A%") (like ?title "Z%"))
                   (like ?title "%le"))]]
    '(["Able"])]
   [:empty-string-is-a-value
    '[:find (min ?text) :where [?p :text/payload ?text]]
    '([""])]])

(defn check! [path corrupt truncated-catalog invalid-range missing reference reference-db]
  (let [{:keys [schema facts]} (edn/read-string (slurp reference))
        [label q expected] (first (filter #(= :cycle-witness-and-independent-minima (first %)) cases))]
    (with-open [conn (d/create-conn reference-db schema)]
      (d/transact! conn facts)
      (with-open [db (bulk/open-db path)]
        (doseq [[label query expected] cases]
          (let [reference-result (d/q query (d/db conn))]
            (verify! [label :expected] expected reference-result)
            (verify! [label :bulk] reference-result (d/q query db))))
        (let [other (bulk/open-db path)]
          (verify! :independent-handle expected (d/q q other))
          (.close other)
          (.close other)
          (rejects! :closed-handle "Bulk database is closed" #(d/q q other))
          (verify! :first-handle-still-open expected (d/q q db)))))
    (with-open [reopened (bulk/open-db path)]
      (verify! [:reopened label] expected (d/q q reopened)))
    (rejects! :missing-store "Cannot open" #(bulk/open-db missing))
    (rejects! :truncated-column "Invalid bulk column" #(bulk/open-db corrupt))
    (rejects! :truncated-catalog "Truncated attribute catalog" #(bulk/open-db truncated-catalog))
    (rejects! :invalid-entity-range "Invalid attribute range" #(bulk/open-db invalid-range))
    (println "BULK-CHECK-PASSED" (count cases) "queries plus handle ownership")))

(defn check-references! [store expected]
  (with-open [db (bulk/open-db store)]
    (doseq [[attr values answer] (edn/read-string (slurp expected))]
      (let [clauses [['?k :dimension/selected '?tag]
                     [(list 'in '?tag values)]
                     ['?e attr '?k]
                     ['?e :fact/score '?score]]]
        (doseq [where [clauses (vec (reverse clauses))]]
          (verify! [attr values] answer
                   (d/q {:find '[(min ?e) (min ?score)] :where where} db))))))
  (println "REFERENCE-CHECK-PASSED"))

(defn check-spill! [path usable?]
  (with-open [db (bulk/open-db path)]
    (if usable?
      (doseq [[label query expected] cases]
        (verify! [label :spill] expected (d/q query db)))
      (do
        (rejects! :spill-directory "Create candidate spill"
                  #(d/q '[:find (min ?n) :where [?e :a/n ?n]] db))
        (verify! :still-usable-after-spill-error '()
                 (d/q '[:find (min ?v) :where [?e :part/empty ?v]] db)))))
  (println "SPILL-CHECK-PASSED" usable?))
