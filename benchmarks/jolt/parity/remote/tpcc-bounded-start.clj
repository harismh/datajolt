(require '[datalevin.core :as d])
(let [[path] *command-line-args*]
  (with-open [conn (d/get-conn path)]
    (d/enable-bounded-remote-writes! conn)
    (let [old @conn
          warehouse (d/entid old [:warehouse/id 1])
          district (d/entid old [:district/key [warehouse 1]])
          before (:warehouse/ytd (d/entity old warehouse))
          start (System/nanoTime)]
      (with-redefs-fn
        {(ns-resolve 'datalevin.core 'read-entities)
         (fn [& _] (throw (ex-info "Whole entity enumeration is forbidden" {})))}
        #(d/with-transaction [tx conn]
           (let [entered (System/nanoTime)]
             (assert (= before (:warehouse/ytd (d/entity @tx warehouse))))
             (let [report (d/transact! tx [[:db/add warehouse :warehouse/ytd (+ 10 before)]
                                          {:db/id -1 :orders/district district :orders/id 500001}
                                          {:db/id -2 :new-order/order -1 :new-order/key [district 500001]}])
                   order (get-in report [:tempids -1])
                   pending (get-in report [:tempids -2])]
               (assert (= order (:new-order/order (d/entity @tx pending))))
               (assert (= (+ 10 before) (:warehouse/ytd (d/entity @tx warehouse))))
               (assert (= before (:warehouse/ytd (d/entity old warehouse)))))
             (d/abort-transact tx)
             (prn {:revision (:revision old)
                   :begin-ms (/ (- entered start) 1e6)
                   :staged-write-ms (/ (- (System/nanoTime) entered) 1e6)}))))
      (assert (= before (:warehouse/ytd (d/entity @conn warehouse))))
      (println "TPC-C-FULL-BOUNDED-START-VERIFIED"))))
