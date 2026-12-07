(require '[ycsb-bench.workload :as workload])

(defn bits [value]
  (Long/toHexString (Double/doubleToLongBits value)))

(let [eta @(ns-resolve 'ycsb-bench.workload 'scrambled-eta)
      zeta @(ns-resolve 'ycsb-bench.workload 'scrambled-zeta)
      second @(ns-resolve 'ycsb-bench.workload 'zipf-second)
      transition0 (/ 1.0 zeta)
      transition1 (/ (+ 1.0 second) zeta)
      witness 0.9519286258039967
      draws (mapcat (fn [d] [(Math/nextDown d) d (Math/nextUp d)])
                    [transition0 transition1 witness])
      cdf (workload/zipf-cdf 110000)]
  (assert (= "3fcb295ee6b6193a" (bits eta)))
  (assert (= 3586841296 (workload/scrambled-rank witness)))
  (prn {:eta (bits eta)
        :rank-thresholds (mapv (fn [u] [(bits u) (workload/scrambled-rank u)]) draws)
        :latest-cdf (mapv (fn [i] (bits (aget cdf i))) [0 1 127 12001 109999])}))
