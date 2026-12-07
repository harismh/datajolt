(ns parity
  (:require [datalevin.core :as d]))

(def schema
  {:customer/name {:db/valueType :db.type/string}
   :customer/region {:db/valueType :db.type/keyword}
   :order/customer {:db/valueType :db.type/ref}
   :order/item {:db/valueType :db.type/keyword}
   :order/backup {:db/valueType :db.type/keyword}
   :order/total {:db/valueType :db.type/long}})

(defn sorted-rows [rows]
  (vec (sort-by pr-str rows)))

(let [[dir] *command-line-args*]
  (with-open [conn (d/create-conn dir schema)]
    (d/transact! conn
                 [{:db/id 1 :customer/name "Aki" :customer/region :east}
                  {:db/id 2 :customer/name "Bo" :customer/region :west}
                  {:db/id 10 :order/customer 1 :order/item :tea
                   :order/backup :tea :order/total 12}
                  {:db/id 11 :order/customer 1 :order/item :cake
                   :order/backup :cake :order/total 25}
                  {:db/id 12 :order/customer 2 :order/item :tea
                   :order/backup :coffee :order/total 40}])
    ;; Exercise both cardinality-one replacement and a retraction before querying.
    (d/transact! conn [[:db/add 11 :order/total 30]
                       [:db/retract 12 :order/item :tea]
                       [:db/add 12 :order/item :coffee]])
    (let [db (d/db conn)
          joined (d/q '[:find ?customer ?name ?item ?total
                        :in $ ?region
                        :where [?customer :customer/region ?region]
                               [?customer :customer/name ?name]
                               [?order :order/customer ?customer]
                               [?order :order/item ?item]
                               [?order :order/total ?total]]
                      db :east)
          repeated (d/q '[:find ?order ?item
                          :where [?order :order/item ?item]
                                 [?order :order/backup ?item]] db)
          projection (d/q '[:find [?name ...]
                            :in $ ?region
                            :where [?customer :customer/region ?region]
                                   [?customer :customer/name ?name]] db :east)
          result {:joined (sorted-rows joined)
                  :repeated (sorted-rows repeated)
                  :projection projection
                  :totals (sorted-rows
                           (d/q '[:find ?order ?total :where
                                  [?order :order/total ?total]] db))}]
      ;; One EDN line is consumed by compare-parity.py from both runtimes.
      (println "PARITY-RESULT" (pr-str result)))))
