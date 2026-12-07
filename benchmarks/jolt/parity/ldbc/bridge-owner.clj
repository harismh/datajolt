(require '[datalevin.core :as d] '[clojure.edn :as edn] '[datalevin.parser :as p] '[ldbc-snb-bench.queries.common])
(let [[dir cases out] *command-line-args*
      original (first (filter #(= :ic5 (:id %)) (:cases (edn/read-string (slurp cases)))))
      compiled (p/query->map (:query original))
      q (assoc compiled :in '[$ [?person ...] ?min-date] :where (vec (drop 2 (:where compiled))))
      owner 4398056519825]
  (with-open [c (d/get-conn dir)]
    (let [before (System/nanoTime)
          rows (d/q q (d/db c) [owner] (last (:inputs original)))]
      (spit out (pr-str rows))
      (println "IC5-MAX-OWNER" owner (count rows) (/ (- (System/nanoTime) before) 1e6)))))
