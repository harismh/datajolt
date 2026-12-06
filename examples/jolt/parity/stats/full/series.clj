(ns stats-series
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]))

(defn capture! [workload output sha before-query count-query resident highwater]
  (let [bindings (edn/read-string (slurp workload))]
    (when-not (= (range 1 147) (map first bindings))
      (throw (ex-info "Expected all 146 STATS-CEB bindings in order" {})))
    (with-open [out (io/writer output)]
      (.write out (str "source_sha,pass,binding,published_count,actual_count,elapsed_ns,"
                       "rss_before_bytes,rss_after_bytes,process_peak_so_far_bytes\n"))
      (doseq [phase ["first" "retained-1" "retained-2"]]
        (doseq [[id expected form] bindings]
          (before-query)
          (let [rss-before (resident)
                start (System/nanoTime)
                actual (count-query form)
                elapsed (- (System/nanoTime) start)
                rss-after (resident)
                peak (highwater)]
            (when-not (and (pos? rss-before) (pos? rss-after) (pos? peak))
              (throw (ex-info "Unable to read process RSS" {:binding id})))
            (.write out (str sha "," phase "," id "," expected "," actual "," elapsed ","
                             rss-before "," rss-after "," peak "\n"))
            (.flush out)
            (when-not (= expected actual)
              (throw (ex-info "Count differs from the published answer"
                              {:pass phase :binding id :expected expected :actual actual})))))
        (println "STATS-PASS" sha phase 146)))
    (println "STATS-VERIFIED" sha 438)))
