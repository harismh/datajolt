(require '[clojure.edn :as edn] '[clojure.java.io :as io])

(let [[path] *command-line-args*
      reports (with-open [r (io/reader path)] (mapv edn/read-string (line-seq r)))
      [bare-first cache-first cache-second bare-second reuse cache-count] reports
      workload (:counts reuse)
      observed (:counts cache-count)]
  (assert (= [:bare :cache :cache :bare :reuse :cache-count] (mapv :phase reports)))
  (doseq [run reports]
    (assert (= [40000 39989 true] ((juxt :queries :distinct-query-text :exact-ordered-vectors) run))))
  (assert (= (:total-blocks workload) (+ (:hits observed) (:misses observed))))
  (assert (= (:total-bytes workload) (+ (:hit-encoded-bytes observed) (:miss-encoded-bytes observed))))
  (assert (= (:decoded-triples workload) (+ (:decoded-triples-on-miss observed)
                                          (:avoided-decoded-triples observed))))
  (assert (<= (:blocks-reused-across-distinct-query-text workload)
              (:distinct-blocks workload) (:total-blocks workload)))
  (assert (<= (:peak-blocks observed) (get-in cache-count [:limits :blocks])))
  (assert (<= (:peak-triples observed) (get-in cache-count [:limits :triples])))
  (prn :POSTING-REPLAY-EXACT (* 40000 (count reports))
       :original-ms (mapv :ms [bare-first bare-second])
       :cache-ms (mapv :ms [cache-first cache-second])
       :same-observed-block-and-byte-stream true))
