(ns math-original-direct
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]))

(defn verify! [test-source dir expected-dir output]
  (let [forms (read-string (str "[" (slurp test-source) "]"))
        queries (into [] (keep (fn [form]
                                 (when (and (seq? form) (= 'd/q (first form)))
                                   (second (second form)))))
                      (tree-seq sequential? seq forms))]
    (assert (= 3 (count queries)))
    (with-open [conn (d/get-conn dir)]
      (doseq [[i q] (map-indexed vector queries)]
        (let [id (inc i)
              expected (set (edn/read-string (slurp (str expected-dir "/fc56446e-q" id "-direct.edn"))))
              actual (set (d/q q (d/db conn)))]
          (assert (= expected actual) (str "Different original direct Math Q" id))
          (spit output (str (pr-str {:direct id :answers (count actual) :matched true}) "\n") :append true)
          (println "MATH-ORIGINAL-DIRECT" id (count actual)))))))
