(require '[datalevin.core :as d]
         '[datalevin-tpcc.txns :as txns])

;; Run on a fresh copy of the closed two-warehouse seed.
(let [[mode out] *command-line-args*
      target (System/getenv "TPCC_STORE")
      input {:w 1 :d 1 :threshold 15}
      reader (d/create-conn target)
      writer (d/create-conn target)]
  (try
    (let [before (txns/stock-level! reader input)
          old (d/db reader)
          warehouse (d/entid old [:warehouse/id 1])
          district (d/entid old [:district/key [warehouse 1]])
          next-id (:district/next-o-id (d/entity old district))
          order (d/entid old [:orders/key [district (dec next-id)]])
          line (:e (first (d/datoms old :ave :order-line/order order)))
          supply (:order-line/stock (d/pull old [:order-line/stock] line))
          supply-id (if (map? supply) (:db/id supply) supply)
          item (:stock/item (d/pull old [:stock/item] supply-id))
          item-id (if (map? item) (:db/id item) item)
          stock (d/entid old [:stock/key [warehouse item-id]])
          qty (:stock/quantity (d/entity old stock))
          low? (< qty (:threshold input))
          new-qty (if low? 99 1)]
      (d/transact! writer [[:db/add stock :stock/quantity new-qty]])
      (let [after (txns/stock-level! reader input)]
        (assert (= (+ (:low-stock before) (if low? -1 1)) (:low-stock after)))
        (when (= mode "historical")
          ;; Supply the view captured before the peer's commit to the original handler.
          (let [db d/db]
            (with-redefs [d/db (fn [c] (if (identical? c reader) old (db c)))]
              (assert (= before (txns/stock-level! reader input)))))
          (assert (= qty (:stock/quantity (d/entity old stock)))))
        (spit out (pr-str {:before before :after after :item item-id
                           :quantity-before qty :quantity-after new-qty}))
        (println "TPC-C-STOCK-SNAPSHOT-VERIFIED" mode (:low-stock before) (:low-stock after))))
    (finally
      (try (d/close writer) (finally (d/close reader))))))
