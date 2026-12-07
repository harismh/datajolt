(require '[datalevin.core :as d] '[datalevin.jolt.remote-wire :as wire] '[ycsb-bench.workload :as w])
(let [uri (first *command-line-args*) fields (mapv #(apply str (repeat 100 (char (+ % 65)))) (range 10))
      dataset (into (sorted-map) (map (fn [i] [(w/application-key i) fields])) (range 10000))
      seeds (take 100 (keys (drop 4000 dataset)))
      reads (volatile! 0) read-ns (volatile! 0) event-ns (volatile! 0)
      read! wire/read! depth-var (ns-resolve 'datalevin.jolt.remote-wire 'check-depth)
      depth! @depth-var depth-ns (volatile! 0) payload-chars (volatile! 0)]
  (with-open [db (d/open-kv uri {:wal? true :wal-durability-profile :strict})]
    (d/open-dbi db "records")
    (doseq [partition (partition-all 100 dataset)]
      (d/transact-kv db "records" (mapv (fn [[key value]] [:put key value]) partition) :string :data))
    (with-redefs-fn {depth-var (fn [text] (let [begin (System/nanoTime) result (depth! text)]
                                            (vswap! payload-chars + (.length ^String text))
                                            (vswap! depth-ns + (- (System/nanoTime) begin)) result))
                      #'wire/read! (fn [& args] (let [begin (System/nanoTime) result (apply read! args)]
                                                    (vswap! read-ns + (- (System/nanoTime) begin))
                                                    (vswap! reads inc) result))}
      (fn []
        (doseq [size [1 20 100] start seeds]
          (let [expected (vec (take size (subseq dataset >= start)))
                begin (System/nanoTime)
                seen (d/get-first-n db "records" size [:at-least start] :string :data)]
            (vswap! event-ns + (- (System/nanoTime) begin))
            (assert (= seen expected))))
        (prn {:requests @reads :payload-chars @payload-chars :public-ms (/ @event-ns 1e6)
              :client-read-ms (/ @read-ns 1e6) :depth-ms (/ @depth-ns 1e6)})))))
