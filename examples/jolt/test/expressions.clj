(ns expressions
  (:require [datalevin.core :as d]))

(def schema
  {:item/name {:db/valueType :db.type/string}
   :item/year {:db/valueType :db.type/long}
   :item/flag {:db/valueType :db.type/boolean}
   :item/variants {:db/valueType :db.type/string :db/cardinality :db.cardinality/many}})

(def fixture
  [{:db/id 1 :item/name "A🧪\nB%_!" :item/year 2000 :item/flag false
    :item/variants ["𐀀" "\ue000"]}
   {:db/id 2 :item/name "Zebra" :item/flag true}
   {:db/id 3 :item/name "Bee" :item/year 1995}
   {:db/id 4 :item/name "aaaab" :item/year 2020}])

(def nullable-min
  '[:find (min ?name) (datalevin-bench.core/sql-min ?year) :in $ ?pattern
    :where [?e :item/name ?name]
           [(like ?name ?pattern)]
           [(get-else $ ?e :item/year :datalevin-bench.core/sql-null) ?year]])

(defn verify! [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "JOB expression fixture mismatch" {:expected expected :actual actual}))))

(defn verify-error! [part f]
  (let [message (try (f) nil (catch Exception e (ex-message e)))]
    (verify! true (boolean (and message (.contains message part))))))

(defn like-result [db text pattern options]
  (d/q '[:find ?answer . :in $ ?text ?pattern ?options
         :where [1 :item/name _]
                [(like ?text ?pattern ?options) ?answer]]
       db text pattern options))

(defn check-like! [db]
  (doseq [[text pattern options expected]
          [["🧪" "_" nil true]
           ["🧪" "__" nil false]
           ["A🧪\nB%_!" "A_\nB!%!_!!" nil true]
           ["🧪\n" "__" nil true]
           ["aaaab" "%a%ab" nil true]
           ["ab" "%ab%ab" nil false]
           ["AB" "%a%" nil false]
           ["a.b[1]" "a.b[1]" nil true]
           ["aXb11" "a.b[1]" nil false]
           ["x%_" "x#%#_" {:escape \#} true]
           ["A" "A!" nil true]
           ["" "%" nil true]
           ["abc" "" nil false]]]
    (verify! expected (like-result db text pattern options)))
  (verify-error! "Can only escape" #(like-result db "x" "!x" nil))
  (verify-error! "string input" #(like-result db nil "%" nil)))

(defn check-expressions! [db]
  (verify! #{[1] [2] [3]}
           (d/q '[:find ?e
                  :where [(or (and (<= 1990 ?year 2005) (not= ?name "X" "X"))
                              (and (missing? $ ?e :item/year) (in ?name ["Zebra"])))]
                         [?e :item/name ?name]
                         [(get-else $ ?e :item/year 0) ?year]]
                db))
  (verify! #{[2]}
           (d/q '[:find ?e :in $ ?year
                  :where [?e :item/name _] [(get-else $ ?e :item/year 0) ?year]]
                db 0))
  (verify! #{[2]}
           (d/q '[:find ?e :where [(= ?present false)] [?e :item/name _]
                  [(not (missing? $ ?e :item/year)) ?present]]
                db))
  (verify! #{[2] [4]}
           (d/q '[:find ?e :where [?e :item/name ?name]
                  [(and (not-like ?name "%B%") (not-in ?e [1]))]]
                db))
  (verify! #{[1] [3]}
           (d/q '[:find ?e :where [?e :item/name ?name]
                  [(in ?name ["Zebra" "aaaab"] true)]]
                db))
  (verify! false (d/q '[:find ?flag . :where [(get-else $ 1 :item/flag true) ?flag]] db))
  (verify! false (d/q '[:find ?flag . :where [(get-else $ 9 :item/flag false) ?flag]] db))
  (verify! false (d/q '[:find ?flag . :where [(missing? $ 1 :item/flag) ?flag]] db))
  (verify! "\ue000" (d/q '[:find ?first . :where [(get-else $ 1 :item/variants "none") ?first]] db))
  (verify! '(["A🧪\nB%_!" 1995]) (d/q nullable-min db "%"))
  (verify! '(["Zebra" nil]) (d/q nullable-min db "Z%"))
  (verify! '() (d/q nullable-min db "%missing%"))
  (verify! #{[false]} (d/q '[:find ?x :in $ :where [(and true false) ?x]] db))
  (verify! #{} (d/q '[:find ?x :in $ :where [(or false nil) ?x]] db))
  (verify! #{[false]} (d/q '[:find ?x :in $ :where [(in false [false nil]) ?x]] db))
  (verify-error! "nil default" #(d/q '[:find ?x :where [(get-else $ 1 :item/year nil) ?x]] db))
  (verify-error! "numeric entity ID"
                 #(d/q '[:find ?x :in $ ?entity :where [(get-else $ ?entity :item/year 0) ?x]] db nil))
  (verify-error! "expects a collection"
                 #(d/q '[:find ?x :in $ :where [(in 1 {1 true}) ?x]] db))
  (verify-error! "Unsupported Jolt query predicate"
                 #(d/q '[:find ?e :where [?e :item/name ?name] [(or true (foreign/call ?name))]] db))
  (verify-error! "unbound predicate variable"
                 #(d/q '[:find ?e :where [?e :item/name "no match"] [(or true (= ?unknown 2))]] db))
  (verify-error! "Value does not match query input binding"
                 #(d/q '[:find ?x :where [(get-else $ 1 :item/year 0) [?x ...]]] db))
  (check-like! db))

(let [[dir] *command-line-args*]
  (with-open [conn (d/create-conn dir schema)]
    (d/transact! conn fixture))
  (with-open [conn (d/get-conn dir)]
    (let [old (d/db conn)]
      (check-expressions! old)
      (d/transact! conn [[:db/add 2 :item/year 1990]])
      (verify! '(["Zebra" nil]) (d/q nullable-min old "Z%"))
      (verify! '(["Zebra" 1990]) (d/q nullable-min (d/db conn) "Z%"))
      (prn {:native-expressions :passed :nullable-min (d/q nullable-min old "%")}))))
