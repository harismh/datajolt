(ns datalevin-jolt.parity.tpcc-handlers
  (:require [clojure.java.io :as io] [datalevin.core :as d]
            [datalevin-tpcc.generate :as gen] [datalevin-tpcc.schema :as schema]
            [datalevin-tpcc.txns :as tx]))

(defn load-small! [conn]
  (let [layout (schema/entity-layout 1)]
    (doseq [[table rows] [["warehouse" (gen/warehouse-rows 42 1)]
                          ["district" (gen/district-rows 42 1)]
                          ["item" (take 4 (gen/item-rows 42))]
                          ["stock" (take 4 (gen/stock-rows 42 1))]
                          ["customer" (take 2 (gen/customer-rows 42 1))]]]
      (d/transact! conn (mapv (fn [i row] (schema/entity-map layout table row (inc i))) (range) rows)))))

(defn results [conn]
  (let [q '[:find ?o ?n :where [?o :orders/district ?district] [?o :orders/id ?n]]
        args {:w 1 :d 1 :c 1}
        lines [{:i-id 1 :supply-w 1 :qty 2} {:i-id 2 :supply-w 1 :qty 3}]
        invalid (assoc args :ol (conj lines {:i-id 100001 :supply-w 1 :qty 1}))
        observed (atom nil)
        rolled (d/with-transaction [scope conn]
                 (#'datalevin-tpcc.txns/new-order-tx! scope invalid
                  (fn [database] (reset! observed (d/q q database)))))
        after-abort (d/q q @conn)
        created (tx/new-order! conn (assoc args :ol lines))
        order-status (tx/order-status! conn args)
        payment (tx/payment! conn (assoc args :c-w 1 :c-d 1 :amount 7.25 :by-name? false))
        stock (tx/stock-level! conn {:w 1 :d 1 :threshold 20})
        delivery (tx/delivery! conn {:w 1 :carrier 7})]
    (assert (= 1 (count @observed)))
    (assert (empty? after-abort))
    {:rollback rolled :staged (vec (sort @observed)) :committed-after-abort (vec after-abort)
     :new-order created :order-status order-status :payment payment :stock-level stock
     :delivery delivery}))

(let [dir (System/getenv "TPCC_STORE") output (System/getenv "TPCC_RESULT")]
  (with-open [conn (d/create-conn dir schema/schema)]
    (load-small! conn)
    (let [answers (with-redefs [tx/now-str (constantly "2026-01-01T00:00:00Z")] (results conn))]
      (spit output (pr-str answers))))
  (with-open [conn (d/get-conn dir)]
    (let [answers (d/q '[:find ?n ?c :where [?o :orders/district ?district] [?o :orders/id ?n] [?o :orders/carrier-id ?c]] @conn)]
      (assert (= #{[3001 7]} answers))))
  (println "TPC-C-FIVE-HANDLERS-OK"))
