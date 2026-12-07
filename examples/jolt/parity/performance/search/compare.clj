(require '[clojure.edn :as edn] '[clojure.string :as str])
(let [paths *command-line-args* engines (mapv #(mapv edn/read-string (str/split-lines (slurp %))) paths)
      projected #(mapv (fn [x] (select-keys x [:label :observed :rows])) %)]
  (assert (apply = (map projected engines)))
  (doseq [e engines] (assert (= (mapv :rows (take 3 e)) (mapv :rows (drop 3 e)))))
  (prn :SEARCH-SUBSET-CHECK (count (first engines)) :vectors (* (count (first engines)) 80)))
