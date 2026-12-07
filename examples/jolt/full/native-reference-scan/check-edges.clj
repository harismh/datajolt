(require '[jolt.ffi :as ffi])
(ffi/load-library (System/getenv "DTLV_SCAN_TEST_LIBRARY"))
(ffi/defcfn check-reference-blocks "dtlv_check_reference_scan" [:uint32] :int)
(let [counts (mapv check-reference-blocks [1 17 424242 4294967295])]
  (assert (= [2048 2048 2048 2048] counts))
  (prn [:verified-mask-cases (reduce + counts) :caller-and-worker counts]))
