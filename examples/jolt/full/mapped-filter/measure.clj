(ns mapped-filter
  (:require [jolt.ffi :as ffi]
            [jolt.native :as native]))

(let [path (System/getenv "DATALEVIN_MAPPED_FILTER_LIBRARY")]
  (ffi/load-library {:darwin path :linux path}))
(ffi/defcfn open-slice "mf_open" [:string :uint64 :uint64] :pointer)
(ffi/defcfn close-slice "mf_close" [:pointer] :void)
(ffi/defcfn buffer "mf_buffer" [:pointer :int] :pointer)
(ffi/defcfn cpp-filter "mf_filter" [:pointer :uint64] :int64)
(ffi/defcfn last-error "mf_error" [] :string)

(defmacro define-filter [name native?]
  (let [args '[^longs meta ^longs ids ^longs billing ^longs roles
               ^bytes billing-present ^bytes roles-present ^bytes words ^longs out]
        body '(let [start (aget meta 0)
                    span (aget meta 1)
                    bill-bit (aget meta 2)
                    role-bit (aget meta 3)
                    n (alength ids)
                    mask-size (alength words)]
                (loop [i 0 kept 0]
                  (if (= i n)
                    kept
                    (let [id (aget ids i)
                          row (if (< id start) -1 (- id start))
                          keep? (if (< row 0) false
                                  (if (>= row span) false
                                    (let [b (+ bill-bit row)
                                          r (+ role-bit row)]
                                      (if (zero? (bit-and (aget billing-present (unsigned-bit-shift-right b 3))
                                                          (bit-shift-left 1 (bit-and b 7))))
                                        false
                                        (if (zero? (bit-and (aget roles-present (unsigned-bit-shift-right r 3))
                                                            (bit-shift-left 1 (bit-and r 7))))
                                          false
                                          (let [role (aget roles row)
                                                byte-index (unsigned-bit-shift-right role 3)]
                                            (if (>= byte-index mask-size) false
                                              (if (zero? (bit-and (aget words byte-index) (bit-shift-left 1 (bit-and role 7))))
                                                false
                                                (<= (aget billing row) 5)))))))))]
                      (if keep?
                        (do (aset out kept id) (recur (inc i) (inc kept)))
                        (recur (inc i) kept))))))]
    (list 'defn name args
          (if native? (list 'jolt.native/native args body) body))))

(define-filter filter-managed false)
(define-filter filter-jolt true)

(defn- check [label expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Mapped filter mismatch" {:label label :expected expected :actual actual}))))

(defn- prefix [xs n]
  (mapv #(aget xs %) (range n)))

(defn- present? [mask bit]
  (not (zero? (bit-and (aget mask (quot bit 8)) (bit-shift-left 1 (mod bit 8))))))

(defn- reference [[meta ids billing roles billing-present roles-present words _]]
  (let [[start span bill-bit role-bit] (seq meta)]
    (into [] (filter (fn [id]
                       (when (<= start id (+ start span -1))
                         (let [i (- id start)
                               role (aget roles i)]
                           (and (present? billing-present (+ bill-bit i))
                                (present? roles-present (+ role-bit i))
                                (>= role 0)
                                (< (quot role 8) (alength words))
                                (present? words role)
                                (<= (aget billing i) 5))))))
          (seq ids))))

(defn- test-edges! []
  (let [meta (long-array [10 8 0 0 1 1 2])
        ids (long-array [17 9 18 10 12 13 15 11 14 16 1000000000000 -1000000000000])
        values (long-array [-1 1 5 1 6 2 0 4])
        roles (long-array [63 63 127 128 63 -1 64 63])
        bill-present (byte-array [-3])
        role-present (byte-array [-1])
        words (byte-array [0 0 0 0 0 0 0 -128 1 0 0 0 0 0 0 -128])
        out (long-array (repeat (alength ids) -999))
        args [meta ids values roles bill-present role-present words out]]
    (doseq [filter-loop [filter-managed filter-jolt]]
      (let [n (apply filter-loop args)]
        (check :signed-bitmap-and-preserved-order [17 10 12 16] (prefix out n))
        (check :independent-edge-oracle (reference args) (prefix out n))
        (check :tail-unwritten -999 (aget out n))
        (check :empty 0 (apply filter-loop (assoc args 1 (long-array 0))))))
    (let [wide (try (apply filter-jolt (assoc args 1 (long-array [Long/MAX_VALUE])))
                    (catch Exception e
                      (if (.contains (ex-message e) "outside the fixnum range")
                        :fixnum-boundary
                        (throw e))))]
      (check :guarded-long-array :fixnum-boundary wide))))

(defn- trial [f read-result expected]
  (let [start (System/nanoTime)
        seen (loop [i 0 seen 0]
               (if (= i 8)
                 seen
                 (recur (inc i) (+ seen (f)))))
        elapsed (- (System/nanoTime) start)]
    (check :repeated-output-count (* 8 (count expected)) seen)
    (check :last-output-in-sample expected (read-result (count expected)))
    (/ elapsed 1000000.0)))

(defn- benchmark [lanes expected]
  (let [order (mapcat (fn [i]
                        (concat (if (even? i)
                                  [:jolt-managed :jolt-kernel]
                                  [:jolt-kernel :jolt-managed])
                                [:cpp-ffi :cpp-to-managed :jolt-transfer-only :jolt-round-trip]))
                      (range 7))
        measure (fn [mode]
                  (let [[run read-result] (get lanes mode)]
                    (trial run read-result expected)))]
    (doseq [mode (take 12 order)] (measure mode))
    (let [measurements (mapv (fn [mode] [mode (measure mode)]) (drop 12 order))]
      (into (sorted-map)
            (map (fn [mode]
                   (let [values (mapv second (filter #(= mode (first %)) measurements))]
                     [mode {:samples-ms values :median-ms (nth (sort values) 2)}])))
            (keys lanes)))))

(defn- with-mapped-data [dir offset count f]
  (let [handle (open-slice dir offset count)]
    (when (ffi/null? handle)
      (throw (ex-info (last-error) {:path dir :offset offset :count count})))
    (try
      (f handle)
      (finally (close-slice handle)))))

(defn- experiment [handle]
  (let [pointers (mapv #(buffer handle %) (range 8))
        [meta-p ids-p billing-p roles-p bill-present-p role-present-p words-p result-p] pointers
        meta (ffi/read-array meta-p :int64 7)
        [start rows bill-offset role-offset bill-bytes role-bytes word-count] (seq meta)
        ids (long-array rows)
        billing (long-array rows)
        roles (long-array rows)
        bill-present (byte-array bill-bytes)
        role-present (byte-array role-bytes)
        words (byte-array (* 8 word-count))
        out (long-array rows)
        managed-result (long-array rows)
        owned [meta ids billing roles bill-present role-present words out]
        input-bytes (+ (* 8 (+ (* 3 rows) word-count)) bill-bytes role-bytes)
        copy-in! (fn []
                   (ffi/read-into! ids-p :int64 ids)
                   (ffi/read-into! billing-p :int64 billing)
                   (ffi/read-into! roles-p :int64 roles)
                   (ffi/read-into! bill-present-p :byte bill-present)
                   (ffi/read-into! role-present-p :byte role-present)
                   (ffi/read-into! words-p :byte words))
        cpp (fn [] (cpp-filter handle rows))
        jolt-managed (fn [] (filter-managed meta ids billing roles bill-present role-present words out))
        jolt-kernel (fn [] (filter-jolt meta ids billing roles bill-present role-present words out))
        cpp-managed (fn []
                      (let [n (cpp)]
                        (ffi/read-into! result-p :int64 managed-result 0 0 n)
                        n))
        jolt-round-trip (fn []
                          (copy-in!)
                          (let [n (jolt-kernel)]
                            (ffi/write-array result-p :int64 out 0 0 n)
                            n))]
    (check :cpp-empty 0 (cpp-filter handle 0))
    (check :cpp-out-of-bounds -1 (cpp-filter handle (inc rows)))
    (copy-in!)
    (let [expected (reference owned)
          n (count expected)]
      (when-not (pos? n) (throw (ex-info "Slice has no survivors" {:start start :count rows})))
      (check :jolt-kernel-count n (jolt-kernel))
      (check :jolt-kernel-ordered-ids expected (prefix out n))
      (check :cpp-count n (cpp-managed))
      (check :cpp-ordered-ids expected (prefix managed-result n))
      (check :jolt-return-count n (jolt-round-trip))
      (check :foreign-output-ordered-ids expected (vec (ffi/read-array result-p :int64 n)))
      (check :jolt-managed-count n (jolt-managed))
      (check :jolt-managed-ordered-ids expected (prefix out n))
      (let [read-managed #(prefix out %)
            read-foreign #(vec (ffi/read-array result-p :int64 %))
            measurements (benchmark {:cpp-ffi [cpp read-foreign]
                                     :cpp-to-managed [cpp-managed #(prefix managed-result %)]
                                     :jolt-managed [jolt-managed read-managed]
                                     :jolt-kernel [jolt-kernel read-managed]
                                     :jolt-transfer-only [(fn []
                                                            (copy-in!)
                                                            (ffi/write-array result-p :int64 out 0 0 n)
                                                            n)
                                                          read-foreign]
                                     :jolt-round-trip [jolt-round-trip read-foreign]}
                                    expected)]
        (prn {:start start :candidates-per-pass rows :passes-per-sample 8 :survivors n
              :checksum (reduce + expected) :presence-bit-offsets [bill-offset role-offset]
              :one-time-metadata-bytes 56
              :cpp-to-managed-bytes-per-pass (* 8 n)
              :jolt-input-bytes-per-pass input-bytes :jolt-output-bytes-per-pass (* 8 n)
              :timing measurements :regions (native/linked-regions)})
        ;; Only owned managed arrays and values leave the mapping scope.
        [owned expected]))))

(defn run-experiment! [dir offset count]
  (test-edges!)
  (let [[owned expected] (with-mapped-data dir offset count experiment)
        n (apply filter-jolt owned)]
    (check :managed-data-retained-after-mapping-close expected (prefix (peek owned) n))
    (println "MAPPED-FILTER-CHECK-PASSED")))

(let [[dir offset count] (if-let [store (System/getenv "DATALEVIN_MAPPED_FILTER_STORE")]
                           [store (System/getenv "DATALEVIN_MAPPED_FILTER_OFFSET")
                            (System/getenv "DATALEVIN_MAPPED_FILTER_COUNT")]
                           *command-line-args*)]
  (run-experiment! dir (parse-long offset) (parse-long count)))
