(require '[datalevin.core :as d])
(let [dir (System/getenv "JOLT_WINDOW_DB")]
  (with-open [c (d/get-conn dir {:n {:db/valueType :db.type/long} :g {:db/valueType :db.type/string}})]
    (d/transact! c [{:db/id 1 :n 4 :g "a"} {:db/id 2 :n 4 :g "a"}
                    {:db/id 3 :n 8 :g "a"} {:db/id 4 :n 4 :g "b"}]))
  (with-open [c (d/get-conn dir)]
    (let [db (d/db c)]
      (doseq [[expected q]
              [[2 '[:find (count ?v) . :where [?e :n ?v]]]
               [4 '[:find (count ?v) . :with ?e :where [?e :n ?v]]]
               [[["a" 2 12] ["b" 1 4]] '[:find ?g (count ?v) (sum ?v) :where [?e :n ?v] [?e :g ?g] :order-by [?g]]]
               [[["a" 3 16] ["b" 1 4]] '[:find ?g (count ?v) (sum ?v) :with ?e :where [?e :n ?v] [?e :g ?g] :order-by [?g]]]
               [[["a"] ["a"] ["a"] ["b"]] '[:find ?g :with ?e :where [?e :g ?g] :order-by [?g]]]
               [nil '[:find (count ?e) . :where [?e :n 999]]]
               [[] '[:find (count ?e) :where [?e :n 999]]]
               [[2 4 8 6.0] '[:find [(count-distinct ?v) (min ?v) (max ?v) (avg ?v)] :where [?e :n ?v]]]
               [#{4 8} '[:find (distinct ?v) . :where [?e :n ?v]]]]]
        (let [actual (d/q q db)]
          (when-not (= expected actual) (throw (ex-info "Aggregate mismatch" {:query q :expected expected :actual actual})))))))
  (println "AGGREGATES-PASSED"))
