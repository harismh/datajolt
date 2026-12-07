;; Keep the original script path for callers of the upstream verifier.
(require '[clojure.java.io :as io])
(load-file (str (io/file (.getParentFile (io/file *file*)) "verify.cljc")))
