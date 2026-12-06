(require '[clojure.edn :as edn] '[clojure.string :as str])

(let [[jolt-log jvm-log answer-key output] *command-line-args*
      answer-ids (set (keys (edn/read-string (slurp answer-key))))
      times (fn [path]
              (mapv (fn [line]
                      (let [[_ run query milliseconds :as fields] (str/split line #",")
                            ms (Double/parseDouble milliseconds)]
                        (assert (and (= 4 (count fields)) (= run "1")
                                     (Double/isFinite ms) (not (neg? ms))) line)
                        [query ms]))
                    (filter #(str/starts-with? % "datalevin,")
                            (str/split-lines (slurp path)))))
      native (times jolt-log)
      original (times jvm-log)]
  (assert (= (mapv first native) (mapv first original)))
  (assert (= 480 (count native) (count answer-ids)))
  (assert (= answer-ids (set (map first native))))
  (spit output
        (str "query,jolt_b37e15163b6198e45a2ecd7a98ad614e50351477_ms,jvm_fc56446e29e0384e4ce5e373c29b6c524c263255_ms\n"
             (str/join "\n" (map (fn [[query native-ms] [_ jvm-ms]]
                                    (str query "," native-ms "," jvm-ms))
                                  native original)) "\n"))
  (println "DSB-ORIGINAL-PASSES" (count native)
           :jolt-seconds (/ (reduce + (map second native)) 1000)
           :jvm-seconds (/ (reduce + (map second original)) 1000)))
