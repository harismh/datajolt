(require '[clojure.java.io :as io] '[clojure.string :as str] '[datalevin.core :as d]
         '[datalevin-bench.core :as bench])
(let [root (System/getenv "JOB_CSV") path (System/getenv "JOB_READER_RECEIPT")
      tables @(ns-resolve 'datalevin-bench.core 'tables)
      cases ["" "," "\n" "\r\r\n\n" "a,b,\r\nc,d" "a,\"x\\\"y\"\n"
             "a,\"x\\qx\",z\n" "a,\"x\\\\y\",z" "a,\"x\r\ny\rzz\",b\n"
             "a,\"open tail\\" "a,\"a\"\"b\",c\n" "a,\"x\\,z\",q"
             (str (apply str (repeat 65535 "A")) ",界\r\n\"multiline\nfield\",最後")]]
  (assert (= 113 (count bench/queries)))
  (assert (= 21 (count tables)))
  (spit path
    (pr-str [(mapv #(vec (d/read-csv %)) cases)
             (vec (d/read-csv "A;'b;c';" :separator \; :quote \'))
             (into (sorted-map)
                   (map (fn [[table _ f]]
                          (with-open [reader (io/reader
                                               (io/file root (str (str/replace table "-" "_") ".csv")))]
                            [table (into [] (comp (take 512) (map (juxt :e :a :v))) (f reader))])))
                   tables)]))
  (println "JOB-ORIGINAL-CSV-ADAPTER-OK"))
