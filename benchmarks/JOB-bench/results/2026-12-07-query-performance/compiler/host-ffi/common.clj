(require '[clojure.edn :as edn] '[clojure.java.io :as io])

(defn measure! [invoke reset-clock native-calls native-ns]
  (let [wires (edn/read-string (slurp (System/getenv "JOB_WIRES")))
        expected (edn/read-string (slurp (System/getenv "JOB_ROWS")))
        smoke? (= "1" (System/getenv "JOB_SMOKE"))]
    (assert (= 113 (count wires) (count expected) (count (set (map first wires)))))
    (assert (= (set (map first wires)) (set (keys expected))))
    (doseq [phase (if smoke? ["smoke"] ["warm" "pass1" "pass2"])]
      (with-open [out (io/writer (io/file (System/getenv "JOB_OUTPUT") (str phase ".ednl")))]
        (doseq [[id wire] (if smoke? (take 1 wires) wires)]
          (reset-clock)
          (let [start (System/nanoTime)
                reply (invoke wire)
                elapsed (- (System/nanoTime) start)
                native (native-ns)
                calls (native-calls)]
            (assert (not (.startsWith ^String reply "!")) reply)
            (assert (= (get expected id) (vec (edn/read-string reply))) (str id " row mismatch"))
            (assert (and (= calls 1) (pos? native) (<= native elapsed)) (str id " clock mismatch"))
            (binding [*out* out]
              (prn [id elapsed native reply])))))
      (println "JOB-FOREIGN-PASS-VERIFIED" phase (if smoke? 1 113)))))
