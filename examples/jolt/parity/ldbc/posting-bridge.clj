(require '[datalevin.core :as d] '[datalevin.jolt.posting-join :as postings])

(let [[dir] *command-line-args*
      many {:db/valueType :db.type/long :db/cardinality :db.cardinality/many}
      schema {:who many :owner many :group many :section many}
      q '[:find ?l ?r ?g :in $ ?x :where [?l :who ?x] [?l :group ?g]
          [?r :owner ?x] [?r :section ?g]]
      checks {3 #{[1 4 10] [2 4 10] [2 4 20] [2 5 20]} 4 #{} 99 #{}}
      facts [[1 :who 3] [1 :group 10] [2 :who 3] [2 :group 10] [2 :group 20]
             [4 :owner 3] [4 :section 10] [4 :section 20] [5 :owner 3] [5 :section 20]
             [9 :who 4] [10 :owner 4] [10 :section 30]]
      initial (d/empty-db dir schema)]
  (binding [d/*sparse-fill* true]
    (d/fill-db initial
               (concat (map #(apply d/datom %) facts)
                       (map #(d/datom % :who 8) (range 100 2250))
                       [(d/datom 2210 :group 1) (d/datom 2230 :owner 8) (d/datom 2230 :section 1)])))
  (d/close-db initial)
  (with-open [conn (d/get-conn dir)]
    (let [old (d/db conn) reader postings/bridge-reader paths (atom #{})]
      (with-redefs [postings/bridge-reader
                    (fn [txn s]
                      (let [run (reader txn s)]
                        (fn [& args]
                          (let [v (apply run args)]
                            (swap! paths conj (if (nil? v) :fallback :matched))
                            v))))]
        (d/with-db conn
          (fn [db]
            (doseq [[x expected] checks] (assert (= expected (d/q q db x))))
            (assert (= #{[2210 2230 1]} (d/q q db 8))))))
      (assert (= #{:matched :fallback} @paths))
      (let [q '[:find ?e ?g ?which :in $ ?x ?lo ?hi :where [?e :who ?x] [?e :group ?g]
                (or-join [?g ?lo ?hi ?which]
                  (and [(= ?g ?lo)] [(ground "lo") ?which])
                  (and [(= ?hi ?g)] [(ground "hi") ?which]))]
            incomplete '[:find ?e ?g :in $ ?x ?lo :where [?e :who ?x] [?e :group ?g]
                         (or-join [?g ?lo] [(= ?g ?lo)] [(< ?lo ?g)])]]
        (assert (= #{[1 10 "lo"] [2 10 "lo"] [2 20 "hi"]} (d/q q old 3 10 20)))
        (assert (= #{[1 10 "lo"] [2 10 "lo"] [1 10 "hi"] [2 10 "hi"]} (d/q q old 3 10 10)))
        (assert (= #{[2210 1 "hi"]} (d/q q old 8 999 1)))
        (assert (= #{[1 10] [2 10] [2 20]} (d/q incomplete old 3 10))))
      (d/transact! conn [[:db/retract 2 :group 20]])
      (assert (= (checks 3) (d/q q old 3)))
      (assert (= #{[1 4 10] [2 4 10]} (d/q q (d/db conn) 3)))
      (println "POSTING-BRIDGE-VERIFIED" @paths))))
