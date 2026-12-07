(ns range-datalog-storage
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [datalevin.jolt.remote-history :as history]
            [ycsb-bench.store :as store]
            [ycsb-bench.workload :as workload]))

(defn profile! [capture revision output]
  (assert (re-matches #"[0-9a-f]{40}" revision))
  (let [receipt (edn/read-string (slurp capture))
        config (:configuration receipt)
        _ (assert (= [:datalog :c 10000] (mapv config [:api :workload :records])))
        dbpath (str (io/file (:database-directory receipt) "server" "ycsb-2"))
        pages (vec (for [i (range 100), n [1 20 100]]
                     [(workload/application-key (+ 4000 i)) n]))
        general (fn [txn revision _schema] #(history/entity txn % revision))
        readers {:general-edn general :schema-strings history/projection-reader}
        order [:general-edn :schema-strings :schema-strings :general-edn
               :general-edn :schema-strings :schema-strings :general-edn]
        db (#'store/open-store! :datalog dbpath (assoc config :mode :embedded :pool-size 1))]
    (try
      (let [reference (mapv (fn [[key n]] (store/scan-records db key n)) pages)
            runs (mapv (fn [mode]
                         (with-redefs [history/projection-reader (get readers mode)]
                           (let [start (System/nanoTime)
                                 result (mapv (fn [[key n]] (store/scan-records db key n)) pages)
                                 elapsed (- (System/nanoTime) start)]
                             (assert (= reference result))
                             {:reader mode :milliseconds (/ elapsed 1e6)})))
                       order)
            observation {:jolt-commit revision :store-commit (:datalevin-jolt-commit receipt)
                         :requests (count pages) :rows (reduce + (map count reference))
                         :all-returned-rows-equal true :runs runs}]
        (spit output (str (pr-str observation) "\n"))
        observation)
      (finally (store/close-store! db)))))
