(require '[clojure.edn :as edn])

(let [[output & inputs] *command-line-args*
      groups
      (mapv
        (fn [input]
          (let [{:keys [cases summary seed jolt-commit jvm-commit]} (edn/read-string (slurp input))
                concurrent (filterv #(= 8 (:threads %)) cases)
                phases (for [case concurrent phase [:warmup :measured]]
                         [(:api case) (:workload case) phase (get case phase)])]
            (assert (= {:exact-final-values 14 :concurrent-invariants 10} summary))
            (assert (= 24 (count phases)))
            (doseq [[_ _ phase {:keys [jolt jvm]}] phases
                    {:keys [operations records sha256]} [jolt jvm]]
              (assert (= (if (= phase :warmup) 20000 100000) (reduce + (vals operations))))
              (assert (= (+ 10000 (:insert operations 0)) records))
              (assert (re-matches #"[0-9a-f]{64}" sha256)))
            {:seed seed :jolt jolt-commit :jvm jvm-commit
             :concurrent-phases (count phases)
             :differing-operation-mix
             (mapv (fn [[api workload phase {:keys [jolt jvm]}]]
                     [api workload phase (:operations jolt) (:operations jvm)])
                   (remove (fn [[_ _ _ {:keys [jolt jvm]}]]
                             (= (:operations jolt) (:operations jvm)))
                           phases))
             :matching-final-digests
             (mapv (fn [[api workload phase _]] [api workload phase])
                   (filter (fn [[_ _ _ {:keys [jolt jvm]}]]
                             (= (:sha256 jolt) (:sha256 jvm)))
                           phases))}))
        inputs)]
  (spit output (str (pr-str groups) "\n"))
  (prn (mapv #(select-keys % [:seed :concurrent-phases]) groups)))
