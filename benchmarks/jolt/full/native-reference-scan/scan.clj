(ns native-reference-scan
  (:require [jolt.native :as native]))

;; The executor lends one read-only block for the duration of a call. The
;; accessors read its packed uint32 values and the word of its key bitmap.
(native/defextern ^long reference-at [^long block ^long lane]
  {:c "dtlv_region_reference_at"})
(native/defextern ^long domain-word [^long block ^long reference]
  {:c "dtlv_region_domain_word"})
(native/defextern ^long lowest-lane [^long nonzero-mask]
  {:c "dtlv_region_lowest_lane"})

(native/defnative reference-mask [block present singleton]
  (loop [remaining present matches 0]
    (if (zero? remaining)
      matches
      (let [lane (lowest-lane remaining)
            bit (bit-shift-left 1 lane)
            key (reference-at block lane)
            qualifies (if (neg? singleton)
                        (not (zero? (bit-and (domain-word block key)
                                             (bit-shift-left 1 (bit-and key 63)))))
                        (= singleton key))]
        (recur (bit-and remaining (bit-not bit))
               (if qualifies (bit-or matches bit) matches))))))

;; Both the REPL and the linkable entry use the same helper and region body.
(def region-params '[^long block ^long present ^long singleton])
(def region-body '((native-reference-scan/reference-mask block present singleton)))

(defn emit! [path]
  (let [{:keys [src sym]} (native/compile-region region-params region-body)]
    (spit path (str src "\nint64_t dtlv_region_run(int64_t block, int64_t present, "
                    "int64_t singleton, int64_t *matches) {\n"
                    "  *matches = " sym "(block, present, singleton);\n"
                    "  return " sym "_status();\n}\n"))
    sym))
