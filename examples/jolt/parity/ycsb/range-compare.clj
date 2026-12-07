(require '[clojure.edn :as edn]
         '[clojure.java.io :as io])
(let [[native-path original-path target] *command-line-args*]
  (binding [*command-line-args* nil]
    (load-file (str (io/file (.getParentFile (io/file *file*)) "compare.clj"))))
  (let [raw (edn/read-string (slurp native-path))
        native (assoc-in raw [:configuration :keep-db?] false)
        original (assoc-in (edn/read-string (slurp original-path)) [:configuration :keep-db?] false)
        compare-case (resolve 'ycsb-parity-compare/compare-case)
        checked (compare-case native original)
        server (get-in native [:storage :server])]
    (assert (= 600000 (get-in native [:configuration :phase-timeout-ms])))
    (assert (= [:separate-process :jlt1] ((juxt :placement :protocol) server)))
    (assert (= (:pid server) (get-in native [:warmup :storage :server :pid])))
    (assert (every? #(< (get-in native [% :seconds]) 600.0) [:warmup :measured]))
    (let [receipt (assoc checked
                         :native (:datalevin-jolt-commit native)
                         :original (:datalevin-jvm-commit original)
                         :server server
                         :native-phase-seconds (mapv #(get-in native [% :seconds]) [:warmup :measured])
                         :jvm-phase-seconds (mapv #(get-in original [% :seconds]) [:warmup :measured])
                         :reopen :local-after-server-exit)]
      (spit target (str (pr-str receipt) "\n"))
      (prn receipt))))
