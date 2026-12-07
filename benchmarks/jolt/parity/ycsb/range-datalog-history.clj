(require '[clojure.edn :as edn]
         '[datalevin.core :as d]
         '[datalevin.jolt.remote-history :as history]
         '[datalevin.jolt.sparse :as sparse])

(let [parse @(ns-resolve 'datalevin.jolt.remote-history 'string-record)
      indexed @(ns-resolve 'datalevin.jolt.remote-history 'name-index)
      names (indexed (zipmap [:example/key :example/greeting :example/payload
                              :other/ns-key (keyword "example" "qualified/name")]
                             (repeat {:db/valueType :db.type/string})))
      _ (assert (nil? (get-in names ["example" "qualified/name"])))
      basic [[1 {:example/key #{"a"} :example/greeting #{"á😀"} :example/payload #{""}}]
             [17 {:example/greeting #{"a}, :payload #{b"} :example/key #{"[, #_ ; )"}}]]
      fallback [[1 {:example/key #{"escaped\" or backslash\\"}}] [1 {:example/key #{"a" "b"}}]
                [1 {:example/key #{17}}] [1 {:example/key #{true}}] [1 {:example/key #{}}]
                [1 {:example/key #{"a"} :else/field #{"b"}}] {:example/key #{"old"}}
                [9223372036854775807 {:example/unknown #{"old schema"}}] [1 {}]]]
  (doseq [d basic] (let [raw (sparse/encode d)] (assert (= (edn/read-string raw) (parse names raw)) raw)))
  (doseq [d fallback] (let [raw (sparse/encode d)] (assert (nil? (parse names raw)) raw)))
  (doseq [bad ["[010 #:example{:key #{\"v\"}}]" "[1 #:example{:key #{\"a\"}, :key #{\"b\"}}]"
               "[1 #:example{:key #{\"v\"},}]" "[1 #:example{:key #{\"v\"}}]x"]]
    (assert (nil? (parse names bad)) bad))
  (let [random (java.util.Random. 79)
        choices ["" "𝄞" "a;#_" "}\"" "\\" "\n" "[" ":" "," "{" " "]
        attrs [:example/key :example/greeting :example/payload]]
    (dotimes [i 2500]
      (let [value (into {} (for [a attrs] [a (hash-set (apply str (repeatedly (inc (.nextInt random 9))
                                                                  #(nth choices (.nextInt random (count choices))))))]))
            d [(inc i) value]
            raw (sparse/encode d)]
        (assert (= d (or (parse names raw) (edn/read-string raw)))))))
  (println "STORED-STRING-RECORDS-VERIFIED"))

(def schema {:row/key {:db/valueType :db.type/string :db/unique :db.unique/value}
             :row/value {:db/valueType :db.type/string :db/noindex true}
             :row/extra {:db/valueType :db.type/string :db/noindex true}
             :row/n {:db/valueType :db.type/long :db/noindex true}})
(def ordered '{:find [?k ?v ?x] :in [$ ?start ?limit]
               :where [[?e :row/key ?k] [(>= ?k ?start)]
                       [?e :row/value ?v] [?e :row/extra ?x]]
               :order-by [?k] :limit ?limit})
(let [path (first *command-line-args*)
      before [["a" "legacy" "x"] ["b" "untouched" "comma, #{ ["] ["c" "🦊" "quote\";"]]
      after [["a" "changed" "x"] ["b" "untouched" "comma, #{ ["] ["c" "𝄞" "quote\";"]
             ["d" "four" "漢字"] ["f" "numeric-sibling" "q"]]]
  (with-open [initial (d/create-conn path schema)]
    (d/transact! initial [{:db/id 1 :row/key "a" :row/value "legacy" :row/extra "x"}
                          {:db/id 2 :row/key "b" :row/value "untouched" :row/extra "comma, #{ ["}
                          {:db/id 3 :row/key "c" :row/value "🦊" :row/extra "quote\";"}]))
  (with-open [c (d/get-conn path)]
    (d/enable-bounded-remote-writes! c)
    (let [old @c
          prepared (d/prepare-q old ordered)]
      (assert (= before (d/execute-prepared prepared ["a" 20])))
      (d/transact! c [[:db/add 1 :row/value "changed"] [:db/add 3 :row/value "𝄞"]
                      {:db/id 4 :row/key "d" :row/value "four" :row/extra "漢字"}
                      {:db/id 5 :row/key "e" :row/value "incomplete"}
                      {:db/id 6 :row/key "f" :row/value "numeric-sibling" :row/extra "q" :row/n 12}])
      (assert (= after (d/execute-prepared prepared ["a" 20])))
      (assert (= (subvec after 1 3) (d/execute-prepared prepared ["b" 2])))
      (assert (= before (d/q ordered old "a" 20)))
      (#'d/with-snapshot-txn @c
        (fn [txn h]
          (let [older (history/projection-reader txn (:revision old) schema)
                current (history/projection-reader txn (:revision h) schema)]
            (doseq [e (range 1 7)]
              (assert (= (history/entity txn e (:revision old)) (older e)))
              (assert (= (history/entity txn e (:revision h)) (current e)))))))))
  (with-open [again (d/get-conn path)]
    (assert (= after (d/q ordered @again "a" 20))))
  (println "PREPARED-HISTORY-PROJECTION-VERIFIED"))
