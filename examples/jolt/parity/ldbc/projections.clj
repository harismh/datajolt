(ns ldbc-projections
  (:require [datalevin.core :as d]
            [ldbc-snb-bench.queries.common :as calendar]))

(defn verify! []
  (let [schema {:group {:db/valueType :db.type/string} :n {:db/valueType :db.type/long}
                :date {:db/valueType :db.type/instant}}
        start #inst "2020-02-28T12:30:00.000Z"
        end #inst "2020-02-29T12:30:00.000Z"]
    (with-open [conn (d/create-conn nil schema)]
      (d/transact! conn [{:db/id 1 :group "A" :n 2 :date start}
                         {:db/id 2 :group "A" :n 5} {:db/id 3 :group "B" :n -2}])
      (let [rows (d/q '[:find ?g (sum ?v) (+ (min ?v) (sum ?v))
                        :where [?e :group ?g] [?e :n ?v]
                        :having [(pos? (sum ?v))] :order-by [1 :desc]] @conn)
            pulled (d/q '[:find (pull ?e [:db/id :group]) (sum ?n)
                          :where [?e :n ?n] :order-by [1 :desc]] @conn)
            dates (d/q '[:find ?e ?end ?minutes :where [?e :date ?begin]
                         [(ldbc-snb-bench.queries.common/add-days ?begin 1) ?end]
                         [(ldbc-snb-bench.queries.common/minutes-between ?begin ?end) ?minutes]] @conn)]
        (assert (= [["A" 7 9]] rows))
        (assert (= [[{:db/id 2 :group "A"} 5] [{:db/id 1 :group "A"} 2]
                    [{:db/id 3 :group "B"} -2]] pulled))
        (assert (= #{[1 end 1440]} (set dates)))
        (println "LDBC-PROJECTIONS-OK" (pr-str [rows pulled dates]))))))
