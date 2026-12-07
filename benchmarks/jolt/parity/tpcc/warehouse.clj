(ns datalevin-jolt.parity.tpcc-warehouse
  (:require [clojure.edn :as edn] [clojure.java.io :as io] [datalevin.core :as d]
            [datalevin-tpcc.common :as common] [datalevin-tpcc.schema :as schema]
            [datalevin-tpcc.generate :as gen]))

;; Load the exact table function from the benchmark. Its surrounding CLI deletes
;; old databases and exits the VM, so this check supplies a fresh path itself.
(with-open [r (java.io.PushbackReader. (io/reader (System/getenv "TPCC_LOADER_SOURCE")))]
  (loop []
    (let [form (read {:eof nil} r)]
      (when-not form (throw (ex-info "load-table! not found" {})))
      (if (and (seq? form) (= ['defn 'load-table!] (take 2 form)))
        (eval form)
        (recur)))))

(def table-key {"warehouse" :warehouse/id "district" :district/key "customer" :customer/key
                "history" :history/customer "orders" :orders/key "new_order" :new-order/order
                "order_line" :order-line/key "stock" :stock/key "item" :item/id})

(defn check-table-counts [db]
  (into (sorted-map) (map (fn [[table a]] [table (d/count-datoms db nil a nil)])) table-key))

(let [path (System/getenv "TPCC_STORE") output (System/getenv "TPCC_RESULT")
      warehouses (parse-long (or (System/getenv "TPCC_WAREHOUSES") "1"))
      wal? (= "strict" (System/getenv "TPCC_WAL"))
      opts (cond-> {:closed-schema? true :wal? wal? :kv-opts {:mapsize 16384}}
             wal? (assoc :wal-durability-profile :strict :wal-sync-mode :fsync))
      layout (schema/entity-layout warehouses)]
  (with-open [c (d/create-conn path schema/schema opts)]
    (if-let [root (System/getenv "TPCC_ROWS")]
      (let [db @c]
        (doseq [table common/table-order]
          (with-open [r (io/reader (io/file root (str table ".ednl")))]
            (load-table! db table (eduction (map edn/read-string) (line-seq r)) layout))))
      (let [rows (gen/population-rows 42 warehouses) db @c]
        (doseq [table common/table-order]
          (load-table! db table (get rows table) layout))))
    (println "TPC-C-LOADED" (check-table-counts @c)))
  (with-open [c (d/get-conn path)]
    (let [counts (check-table-counts @c)]
      (assert (= (conj (mapv #(* warehouses %) [1 10 30000 30000 30000 9000 100000]) common/item-count)
                 (mapv counts ["warehouse" "district" "customer" "history" "orders" "new_order" "stock" "item"])))
      (spit output (pr-str {:counts counts :facts (d/count-datoms @c nil nil nil)}))
      (println "TPC-C-WAREHOUSE-REOPEN-OK" counts))))
