(ns install-reference-scan
  (:require [jolt.ffi :as ffi] [jolt.native :as native]
            [native-reference-scan :as scan]))

(ffi/load-library (System/getenv "DATALEVIN_JOLT_COLUMNS_LIBRARY"))
(ffi/defcfn install-entry "dtlv_region_install" [:uint64 :uint64] :int)

(defn install! []
  (let [run (native/native-fn scan/region-params scan/region-body 'native-reference-scan)
        {:keys [sym]} (native/compile-region scan/region-params scan/region-body)
        ;; v0.8.33 exposes the scalar entry/status addresses used by native-fn
        ;; through Chez. Managed arrays cannot be passed through this interface.
        addr (fn [s] (jolt.scheme/call "jolt-native-entry" s))]
    (assert (= :jit (get (native/linked-regions) sym)))
    (assert (zero? (run 0 0 -1)))
    (assert (zero? (install-entry (addr sym) (addr (str sym "_status")))))
    (prn [:installed-reference-scan :jit sym])))
