(require '[datalevin.core :as d])

(defn counts [path]
  (let [conn (d/get-conn path)]
    (try
      (d/with-db conn
        (fn [db]
          {:revision (:revision db)
           :total (d/count-datoms db nil nil nil)
           :by-attribute (into (sorted-map)
                               (map (fn [attr] [attr (d/count-datoms db nil attr nil)]))
                               (keys (:schema db)))}))
      (finally (d/close conn)))))

(let [original (counts (System/getenv "DATALEVIN_ORIGINAL_JOB_STORE"))
      canonical (counts (System/getenv "DATALEVIN_CANONICAL_JOB_STORE"))
      output (System/getenv "DATALEVIN_JOB_COUNTS_OUTPUT")]
  (assert (= [21 1] [(:revision original) (:revision canonical)]))
  (assert (= 277878454 (:total original) (:total canonical)))
  (assert (= (:by-attribute original) (:by-attribute canonical)))
  (assert (= (:total original) (reduce + (vals (:by-attribute original)))))
  (when output
    (spit output (str (pr-str {:original original :canonical canonical}) "\n")))
  (println "TRANSACTIONAL-JOB-ATTRIBUTE-COUNTS-VERIFIED"
           (count (:by-attribute original)) (:total original)))
