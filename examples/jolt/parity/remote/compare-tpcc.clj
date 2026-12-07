(require '[clojure.edn :as edn])

(let [[native-path jvm-path] *command-line-args*
      [native jvm] (map #(edn/read-string (slurp %)) [native-path jvm-path])
      expected-keys [:invariants :protocol :new-orders :committed-new-orders :rolled-back-new-orders]]
  (assert (= :ok (:invariants native) (:invariants jvm)))
  (assert (= (select-keys native expected-keys) (select-keys jvm expected-keys)))
  (assert (= (update-vals (:stats native) :count) (update-vals (:stats jvm) :count)))
  (doseq [key [:payments :customer-payments]
          :let [left (key native) right (key jvm)]]
    (assert (= (set (keys left)) (set (keys right))))
    (doseq [[district {:keys [amount count]}] left
            :let [expected (right district)]]
      (assert (= count (:count expected)))
      (assert (< (abs (- amount (:amount expected))) 0.000001))))
  (prn {:status :match
        :orders (:new-orders native)
        :operations (update-vals (:stats native) :count)
        :native-measured-seconds (:elapsed native) :jvm-measured-seconds (:elapsed jvm)}))
