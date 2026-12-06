(ns datalevin-jolt.parity.freeze-warehouse
  (:require [clojure.java.io :as io] [datalevin-tpcc.generate :as gen]
            [datalevin-tpcc.common :as common]))

(let [root (io/file (System/getenv "TPCC_ROWS"))
      warehouses (parse-long (or (System/getenv "TPCC_WAREHOUSES") "1"))
      rows (gen/population-rows 42 warehouses)]
  (assert (.mkdir root))
  (doseq [table common/table-order]
    (with-open [writer (io/writer (io/file root (str table ".ednl")))]
      (let [n (reduce (fn [n row] (.write writer (pr-str row)) (.write writer "\n") (inc n))
                      0 (get rows table))]
        (println "TPC-C-GENERATED" table n))))
  (println "TPC-C-WAREHOUSE-INPUT-OK"))
