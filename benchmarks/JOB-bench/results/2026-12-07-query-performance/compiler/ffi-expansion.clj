;; Run from the repository root in the shipped Jolt REPL.
(require '[clojure.string :as str] '[jolt.ffi :as ffi])

(doseq [[path name symbol types result]
        [["src/datalevin/jolt/columns.jolt" 'execute "dtlv_bulk_query"
          [:pointer :string] :string]
         ["src/datalevin/jolt/transactional_columns.jolt" 'open-txn "dtlv_bulk_open_txn"
          [:pointer :uint :string] :pointer]]]
  (let [prefix (str "(ffi/defcfn " name " ")
        source (some #(when (str/starts-with? % prefix) %)
                     (str/split-lines (slurp path)))
        expanded (macroexpand-1 (read-string source))]
    (assert (= (list 'def name (list 'jolt.ffi/__cfn symbol types result)) expanded))
    (prn expanded)))
(println "JOB-FFI-EXPANSION-CHECK-PASSED")
