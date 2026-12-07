(ns exact-probe
  (:require [clojure.edn :as edn]
            [jolt.ffi :as ffi]))

(let [library (System/getenv "DATALEVIN_EXACT_PROBE_LIBRARY")]
  (ffi/load-library {:darwin library :linux library}))
(ffi/defcfn probe "dtlv_exact_ref_probe" [:string :uint64] :string)

(defn check! [path facts phase]
  (let [raw (probe path facts)]
    (when (.startsWith raw "!")
      (throw (ex-info "Native reference probe failed" {:message raw})))
    (let [stats (edn/read-string raw)
          expected [63 64 1023 1024 4096 1048575]]
      (assert (= expected (:cold-matches stats) (:retained-matches stats)))
      (assert (= [63 64 1023 1024] (:subset-matches stats)))
      (assert (= [63 64] (:clipped-matches stats)))
      (assert (= 0 (:empty stats)))
      (if (= :baseline phase)
        (do
          (assert (not= (count expected) (:cold stats)))
          (println "EXACT-COUNT-RED" (pr-str stats)))
        (do
          (assert (= [6 6 4 2] (mapv stats [:cold :retained :subset :clipped])))
          (assert (= {:builds 1 :build-rows 1048576 :cold 1 :retained 3 :emitted 18}
                     (select-keys (:exact stats) [:builds :build-rows :cold :retained :emitted])))
          (assert (= 1 (get-in stats [:after-dense :fallbacks])))
          (assert (= 1048576 (:budget-scan stats)))
          (assert (= 0 (get-in stats [:budget :build-rows]) (get-in stats [:narrow :build-rows])))
          (println "EXACT-COUNT-GREEN" (pr-str stats)))))))
