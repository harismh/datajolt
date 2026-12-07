(require '[clojure.edn :as edn] '[datalevin.jolt.columns :as columns])

(let [forms (edn/read-string (slurp (System/getenv "JOB_FORMS")))
      expected (edn/read-string (slurp (System/getenv "JOB_ROWS")))]
  (assert (= 113 (count forms) (count (set (map first forms))) (count expected)))
  (spit (System/getenv "JOB_WIRES")
        (pr-str (mapv (fn [[id form]]
                        (let [wires (atom [])
                              rows (get expected id)]
                          (assert (some? rows) (str id " missing oracle"))
                          (assert (= rows
                                     (columns/execute-in (fn [wire]
                                                           (swap! wires conj wire)
                                                           (pr-str rows))
                                                         form [])))
                          (assert (= 1 (count @wires)) (str id " expected one physical plan"))
                          [id (first @wires)]))
                      forms))))
(println "JOB-WIRES-FROZEN 113")
