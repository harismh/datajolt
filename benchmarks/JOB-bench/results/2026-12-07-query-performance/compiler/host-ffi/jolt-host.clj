(require '[datalevin.jolt.columns :as columns] '[jolt.ffi :as ffi])

(ffi/defcfn reset-clock "dtlv_job_clock_reset" [] :void)
(ffi/defcfn native-calls "dtlv_job_clock_calls" [] :uint64)
(ffi/defcfn native-ns "dtlv_job_clock_ns" [] :uint64)

(load-file (System/getenv "JOB_COMMON"))
(let [handle (columns/open-handle (System/getenv "JOB_STORE"))]
  (assert (not (ffi/null? handle)) (columns/last-error))
  (try
    (measure! (fn [wire] (columns/execute handle wire)) reset-clock native-calls native-ns)
    (finally (columns/close-handle handle))))
