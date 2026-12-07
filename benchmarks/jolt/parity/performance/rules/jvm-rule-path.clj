(ns openrulebench-jvm-path
  (:require [datalevin.core :as d]
            [datalevin.query :as q]
            [openrulebench.core :as bench]
            [openrulebench.datalevin :as backend])
  (:import [java.nio.file Paths] [jdk.jfr Recording]))

(defn compare-paths! [output recording]
  (let [task (bench/require-benchmark-task "tc:500k-cyclic-bf")
        edges (bench/generate-task-data task)
        conn (backend/create-tc-db edges)
        full-scan (ns-resolve 'datalevin.rules '*bound-transitive-full-scan?*)
        saturation (ns-resolve 'datalevin.rules '*bound-transitive-saturation?*)
        specialized (ns-resolve 'datalevin.rules '*bound-transitive-eav?*)]
    (try
      (let [db (d/db conn)
            seed (:bound-value task)
            _ (d/analyze db)
            run (fn [flags binding]
                  (with-bindings (assoc flags #'q/*cache?* false)
                    (let [start (System/nanoTime)
                          rows (backend/run-tc-query db binding seed)]
                      [rows (/ (- (System/nanoTime) start) 1e6)])))
            [expected _] (run {} :bf)
            modes [[:normal {} :bf]
                   [:without-saturation {saturation false} :bf]
                   [:index-only {full-scan false} :bf]
                   [:index-only-exhaustive {full-scan false saturation false} :bf]
                   [:reverse {} :fb]]]
        (assert (= 2000 (count expected)))
        (with-open [r (Recording. (jdk.jfr.Configuration/getConfiguration "profile"))]
          (.start r)
          (doseq [pass (range 5)
                  [mode flags binding] modes]
            (let [[answers elapsed] (run flags binding)]
              (assert (= expected answers))
              (spit output (str (pr-str {:mode mode :binding binding :sample pass :milliseconds elapsed
                                         :rows (count answers)
                                         :specialized? @specialized}) "\n")
                    :append true)))
          (.stop r)
          (.dump r (Paths/get recording (make-array String 0)))))
      (finally (d/close conn)))))
