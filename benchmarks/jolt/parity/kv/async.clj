(ns kv-write-async-parity
  (:require [datalevin.core :as d]))

(defn- run-async! [db]
  (let [seen (atom [])
        success (promise)
        failure (promise)
        store! (fn [rows callback]
                 (d/transact-kv-async db "records" rows :string :long callback))]
    (let [ok (store! [[:put "ok" 7]]
                     (fn [value] (swap! seen conj value) (deliver success value)))]
      (assert (= :transacted @ok (deref success 30000 :timeout)))
      (assert (realized? ok)))
    (let [no (store! [[:put "discard" 9] [:put "ok" 8 #{:nooverwrite}]]
                     (fn [e] (swap! seen conj :error) (deliver failure e)))]
      (assert (try @no false (catch Throwable _ true)))
      (assert (instance? Throwable (deref failure 30000 nil))))
    (let [jobs (mapv #(store! [[:put (str "row-" %) %]] nil) (range 128))]
      (assert (every? #(= :transacted (deref % 30000 :timeout)) jobs)))
    @seen))

(defn run-probe [path output]
  (let [db (d/open-kv path {:mapsize 4 :wal? false})
        receipts (try (d/open-dbi db "records") (run-async! db) (finally (d/close-kv db)))
        db (d/open-kv path)]
    (try
      (d/open-dbi db "records")
      (let [rows (vec (d/get-range db "records" [:all] :string :long))]
        (assert (= [:transacted :error] receipts))
        (assert (= 129 (count rows)))
        (assert (= 7 (d/get-value db "records" "ok" :string :long)))
        (assert (nil? (d/get-value db "records" "discard" :string :long)))
        (spit output (pr-str [receipts rows])))
      (finally (d/close-kv db)))))

(when (seq *command-line-args*)
  (apply run-probe *command-line-args*)
  (shutdown-agents))
