(ns ordered-min-fixture
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]))

(def cycle-min
  '[:find (min ?label) (min ?score)
    :where [?sensor :sensor/label ?label]
    [?wire :wire/sensor ?sensor] [?wire :wire/receiver ?receiver]
    [?receiver :receiver/score ?score]
    [?return :return/receiver ?receiver] [?return :return/sensor ?sensor]])

(def late-min
  '[:find (min ?rank)
    :where [?item :late/rank ?rank] [?match :late/owner ?item] [?match :late/status 1]])

(def unicode-min
  (mapv #(if (= % '[?sensor :sensor/label ?label])
           '[?sensor :sensor/unicode-label ?label]
           %)
        cycle-min))

(def cases
  [[:independent-cycle cycle-min [["A" -20]]]
   [:unicode unicode-min [["😀" 1]]]
   [:embedded-nul (conj cycle-min '[?sensor :sensor/class "nul"]) [["A" 7]]]
   [:nul-value (conj cycle-min '[?sensor :sensor/class "nul"] '[(< ?score 10)])
    [["A\u0000" 7]]]
   [:late late-min [[4096]]]
   [:absent (conj late-min '[?match :late/status 2]) []]
   [:wide '[:find (min ?rank) :where [?e :wide/rank ?rank] [?edge :wide/owner ?e]] [[-7]]]
   [:all-null '[:find (datalevin-bench.core/sql-min ?missing)
                :where [?sensor :sensor/class "unicode"]
                [(get-else $ ?sensor :sensor/missing :datalevin-bench.core/sql-null) ?missing]]
    [[nil]]]])

(defn seed! [root]
  (let [{:keys [facts schema]} (edn/read-string (slurp (str root "/manifest.edn")))]
    (with-open [conn (d/create-conn (str root "/store") schema {:wal? false})]
      (assert (= facts (:facts (d/fill-transactional-columns! conn (str root "/columns") facts))))))
  (println "ORDERED-MINIMUM-FIXTURE-SEEDED"))

(defn check! [root]
  (doseq [phase [:opened :reopened]]
    (with-open [conn (d/get-conn (str root "/store"))]
      (d/with-db conn
        (fn [db]
          (doseq [pass [:first :retained]
                  [label form expected] cases]
            (prn [:case phase pass label])
            (let [start (System/nanoTime)
                  row (vec (d/q form db))]
              (assert (= row expected) (pr-str [phase label expected row]))
              (prn [:result phase pass label (/ (- (System/nanoTime) start) 1e6) row])))
          (let [broken (conj cycle-min '[(= (subs ?label 0 1000) "bad")])
                error (try (d/q broken db) nil (catch Exception e (ex-message e)))]
            (assert (= "Invalid subs arguments" error) (pr-str error))
            (assert (= [["A" -20]] (vec (d/q cycle-min db)))))))))
  (println "ORDERED-MINIMUM-FIXTURE-VERIFIED"))

(defn snapshot! [root]
  (let [store (str root "/store")
        current [["!new" -20]]
        prior [["A" -20]]]
    (with-open [conn (d/get-conn store)
                peer (d/get-conn store)]
      (let [old (d/db conn)]
        (d/with-db conn
          (fn [pinned]
            (assert (= prior (vec (d/q cycle-min pinned))))
            (d/transact! peer [[:db/add 2 :sensor/label "!new"]])
            (assert (= prior (vec (d/q cycle-min pinned))))))
        (assert (= prior (vec (d/q cycle-min old))))
        (assert (= current (vec (d/q cycle-min (d/db peer))))))))
  (println "ORDERED-MINIMUM-SNAPSHOT-VERIFIED"))
