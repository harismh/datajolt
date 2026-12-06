(ns datalevin.jolt.bulk
  (:require [clojure.edn :as edn] [clojure.java.io :as io]))

(def batch-size 4096)

(defn staged-input
  "Consume a single-pass source once. The short-lived file can replay an
  aborted native transaction after map growth without repeating user code."
  [datoms convert needs-whole? run]
  (let [file (java.io.File/createTempFile "datalevin-fill-" ".edn")]
    (try
      (let [whole? (volatile! false)]
        (with-open [out (io/writer file)]
          (binding [*print-length* nil *print-level* nil *print-readably* true *print-meta* false]
            (transduce (comp (map convert) (partition-all batch-size))
                       (completing (fn [_ batch]
                                     (when (and (not @whole?) (some needs-whole? batch))
                                       (vreset! whole? true))
                                     (.write out (pr-str batch))
                                     (.write out "\n"))) nil datoms)))
        (run (fn [f initial]
               (with-open [in (io/reader file)]
                 (transduce (map edn/read-string) (completing f) initial (line-seq in))))
             @whole?))
      (finally (.delete file)))))
