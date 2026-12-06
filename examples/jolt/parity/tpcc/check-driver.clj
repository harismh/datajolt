(ns tpcc-driver-receipt
  (:require [clojure.edn :as edn]))

(defn verify [a b]
  (let [[x y] (map #(edn/read-string (slurp %)) [a b])]
    (assert (= :ok (:invariants x) (:invariants y)))
    (doseq [k [:protocol :new-orders :committed-new-orders :rolled-back-new-orders]]
      (assert (and (contains? x k) (contains? y k) (= (get x k) (get y k)))))
    (assert (= 5 (count (:stats x)) (count (:stats y))))
    (assert (= (update-vals (:stats x) :count) (update-vals (:stats y) :count)))
    (doseq [k [:payments :customer-payments]]
      (assert (= (set (keys (k x))) (set (keys (k y)))))
      (doseq [[district {:keys [amount count]}] (k x)]
        (let [v (get (k y) district)]
          (assert (= count (:count v)))
          (assert (< (abs (- amount (:amount v))) 0.000001)))))
    (println "TPC-C-FULL-DRIVER-COMPARED" (:protocol x) (:new-orders x))))
