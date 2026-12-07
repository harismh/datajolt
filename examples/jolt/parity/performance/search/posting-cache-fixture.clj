(require '[datalevin.jolt.kv-codec :as codec])
(let [make-cache @(ns-resolve 'search-posting-control 'cache-method)
      block-limit (ns-resolve 'search-posting-control 'block-limit)
      triple-limit (ns-resolve 'search-posting-control 'triple-limit)
      decode (fn [bytes] (vec (repeat (quot (alength ^bytes bytes) 12) [(aget ^bytes bytes 0) 0 0])))
      payload (fn [tag amount] (let [b (byte-array (* 12 amount))] (aset-byte b 0 (byte tag)) b))
      metrics (volatile! {})]
  (with-redefs-fn {block-limit 3 triple-limit 4}
    (fn []
      (let [lookup (make-cache decode metrics)
            get-block #(lookup (codec/encode :id %1) (payload %1 %2))]
        (assert (= [[1 0 0] [1 0 0]] (get-block 1 2)))
        (get-block 2 1)
        (get-block 1 2)
        (get-block 3 2)
        (assert (= 1 (:evictions @metrics)))
        (get-block 1 2)
        (get-block 2 1)
        (assert (= 2 (:hits @metrics)))
        (assert (= 4 (:misses @metrics)))
        (assert (= 2 (:evictions @metrics)))
        (assert (= 4 (:peak-triples @metrics)))
        (get-block 4 5)
        (get-block 4 5)
        (assert (= 6 (:misses @metrics)))
        (assert (= 4 (:peak-triples @metrics))))))
  (vreset! metrics {})
  (with-redefs-fn {block-limit 2 triple-limit 100}
    (fn []
      (let [lookup (make-cache decode metrics)]
        (doseq [id [1 2 3]]
          (lookup (codec/encode :id id) (payload id 1)))
        (assert (= 2 (:peak-blocks @metrics)))
        (assert (= 1 (:evictions @metrics))))))
  (println "POSTING-CACHE-BOUND-VERIFIED"))
