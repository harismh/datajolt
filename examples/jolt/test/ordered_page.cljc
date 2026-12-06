(require '[datalevin.core :as d])
#?(:jolt (require '[datalevin.jolt.query :as query]))

(let [dir (or (first *command-line-args*)
              (str (System/getProperty "java.io.tmpdir") "/ordered-page-" (java.util.UUID/randomUUID)))
      schema {:k {:db/valueType :db.type/string}
              :flag {:db/valueType :db.type/boolean :db/noindex true}
              :tag {:db/valueType :db.type/string :db/cardinality :db.cardinality/many}}
      base '{:find [?k ?e ?flag] :in [$ ?start ?end ?page]
             :where [[?e :k ?k] [(>= ?k ?start)] [(<= ?k ?end)] [?e :flag ?flag]]
             :order-by [[?k :asc ?e :desc]] :limit ?page}
      rows [{:db/id 1 :k "a" :flag false} {:db/id 2 :k "aa" :flag true}
            {:db/id 3 :k "ab"} {:db/id 4 :k "b" :flag true :tag ["first" "second"]}
            {:db/id 5 :k "b" :flag false} {:db/id 6 :k "z" :flag true}
            {:db/id 7 :k "é" :flag true} {:db/id 8 :k "😀" :flag false}
            {:db/id 9 :k "\uE000" :flag true}]]
  (with-open [conn (d/get-conn dir schema)]
    (d/transact! conn rows))
  (with-open [conn (d/get-conn dir)]
    (let [db (d/db conn)
          asc (d/prepare-q db base)
          desc (d/prepare-q db (assoc base :order-by '[[?k :desc ?e :asc]]))
          strict (assoc base :where '[[?e :k ?k] [(> ?k ?start)] [(< ?k ?end)] [?e :flag ?flag]])
          tags '{:find [?k ?tag] :in [$ ?key ?page] :where [[?e :k ?k] [(>= ?k ?key)] [?e :tag ?tag]]
                 :order-by [[?k :asc ?tag :desc]] :limit ?page}]
      (assert (= [["aa" 2 true] ["b" 5 false]] (d/execute-prepared asc ["aa" "z" 2])))
      (assert (= [["b" 5 false] ["b" 4 true]] (d/execute-prepared asc ["b" "b" 8])))
      (assert (= [["z" 6 true] ["b" 4 true]] (d/execute-prepared desc ["aa" "z" 2])))
      (assert (= [["é" 7 true]] (d/execute-prepared asc ["é" "é" 1])))
      (assert (= [["\uE000" 9 true]] (d/execute-prepared desc ["é" "\uE000" 1])))
      (assert (= [["a" 1 false] ["aa" 2 true] ["b" 5 false] ["b" 4 true]
                  ["z" 6 true] ["é" 7 true] ["😀" 8 false] ["\uE000" 9 true]]
                 (d/q (assoc base :in '[$ ?page] :where '[[?e :k ?k] [?e :flag ?flag]]) db 9)))
      (assert (empty? (d/execute-prepared asc ["z" "a" 3])))
      (assert (= [["aa" 2 true]] (d/q strict db "a" "b" 10)))
      (assert (= [["b" "second"] ["b" "first"]] (d/q tags db "b" 2)))
      #?(:jolt
         (let [events (atom [])]
           (binding [query/*access-observer* #(swap! events conj %)]
             (d/execute-prepared asc ["b" "z" 1]))
           (assert (= [[:ave 2]] (mapv (juxt :method :visited) @events)))))
      (d/transact! conn [[:db/add 4 :flag false]])
      (assert (= [["b" 5 false] ["b" 4 false]] (d/execute-prepared asc ["b" "b" 9]))))))
(println "ORDERED-PAGE-PASSED")
