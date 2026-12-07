(ns reference-scan-coverage
  (:require [clojure.edn :as edn] [clojure.java.io :as io]
            [datalevin.core :as d] [jolt.ffi :as ffi]))

(ffi/defcfn blocks "dtlv_region_calls" [] :uint64)
(ffi/defcfn lanes "dtlv_region_lanes" [] :uint64)
(ffi/defcfn occupied "dtlv_region_occupied" [] :uint64)
(ffi/defcfn matched "dtlv_region_matched" [] :uint64)
(ffi/defcfn singletons "dtlv_region_single_calls" [] :uint64)

(defn counters [] (mapv (fn [f] (f)) [blocks lanes occupied matched singletons]))

(defn capture! [path]
  (let [forms (edn/read-string (slurp (System/getenv "JOB_FORMS")))
        answers (edn/read-string (slurp (System/getenv "JOB_ROWS")))]
    (assert (= 113 (count forms) (count answers)))
    (with-open [conn (d/get-conn (System/getenv "JOB_STORE")) out (io/writer path)]
      (d/with-db conn
        (fn [db]
          (doseq [[id form] forms]
            (let [before (counters)
                  rows (vec (d/q form db))
                  delta (mapv - (counters) before)]
              (assert (= rows (get answers id)) (str "Coverage answer mismatch: " id))
              (.write out (str (pr-str {:query (subs (name id) 2) :rows rows :counters delta}) "\n"))
              (.flush out)))))))
  (prn [:verified-region-coverage 113 (counters)]))
