(require '[datalevin.server :as server]
         '[datalevin.jolt.lmdb :as lmdb]
         '[datalevin.jolt.remote-wire :as wire])
(import '[java.io DataOutputStream])

(let [output (first *command-line-args*)
      writes (volatile! 0)
      write-ns (volatile! 0)
      frame-bytes (volatile! 0)
      rows (volatile! 0)
      max-page (volatile! 0)
      calls (volatile! 0)
      ns (volatile! 0)
      reduce! lmdb/reduce-bytes
      binary-writer (ns-resolve 'datalevin.jolt.remote-wire 'write-page!)
      instrument (fn [send!]
                   (fn [{:keys [^DataOutputStream out] :as streams} response]
                     (let [before (.size out)
                           begin (System/nanoTime)
                           result (send! streams response)
                           value (:value response)]
                       (when (and (vector? value) (vector? (first value)))
                         (vswap! write-ns + (- (System/nanoTime) begin))
                         (vswap! frame-bytes + (- (.size out) before))
                         (when (zero? (mod (vswap! writes inc) 100))
                           (spit output
                                 (pr-str {:pages @calls :rows @rows :max-page @max-page
                                          :cursor-decode-ms (/ @ns 1e6)
                                          :frames @writes :frame-bytes @frame-bytes
                                          :encode-write-ms (/ @write-ns 1e6)}))))
                       result)))
      bindings
      {#'lmdb/reduce-bytes
       (fn [tx direction start include-start? stop include-stop? step init]
         (let [begin (System/nanoTime)
               result (reduce! tx direction start include-start? stop include-stop? step init)]
           (when (and start (vector? result))
             (vswap! calls inc)
             (vswap! rows + (count result))
             (vswap! max-page max (count result))
             (vswap! ns + (- (System/nanoTime) begin)))
           result))}]
  (with-redefs-fn
    (assoc bindings (or binary-writer #'wire/write!) (instrument (if binary-writer @binary-writer wire/write!)))
    #(apply server/-main (rest *command-line-args*))))
