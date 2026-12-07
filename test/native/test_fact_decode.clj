(ns full.test-fact-decode
  (:require [clojure.test :refer [deftest is run-tests]]
            [full.fact-decode :as facts]))

(defn be [n width]
  (mapv #(unchecked-byte (bit-and 255 (unsigned-bit-shift-right n (* 8 %))))
        (range (dec width) -1 -1)))

(defn string-record [eid attr text]
  (let [bs (mapv #(unchecked-byte %) (.getBytes ^String text "UTF-8"))]
    (byte-array (concat (be eid 8) [(unchecked-byte attr)] (be (count bs) 4) bs))))

(defn numeric-record [eid attr n]
  (byte-array (concat (be eid 8) [(unchecked-byte attr)] (be n 8))))

(deftest independent-wire-records
  (let [text (string-record 9 3 "A\u0000🧪")
        decoded (facts/decode-one text 0 "s")]
    (is (= 9 (:entity decoded)))
    (is (= 3 (:attribute decoded)))
    (is (= "A\u0000🧪" (:value decoded)))
    (is (= (alength text) (:next-offset decoded))))
  (doseq [n [Long/MIN_VALUE -1 0 1 Long/MAX_VALUE]]
    (is (= n (:value (facts/decode-one (numeric-record 1 2 n) 0 "l")))))
  (is (thrown? Exception (facts/decode-one
                           (byte-array [1 2]) 0 "l")))
  (is (thrown? Exception (facts/decode-one
                           (byte-array (concat (be 1 8) [3] [128 0 0 0])) 0 "s")))
  (is (= "\uFFFD(" (:value (facts/decode-one
                              (byte-array (concat (be 1 8) [3] [0 0 0 2] [195 40])) 0 "s"))))
  (is (thrown? Exception (facts/decode-one (numeric-record 1 2 0) 0 "r")))
  (is (thrown? Exception (facts/decode-one (string-record 0 2 "bad") 0 "s")))
  (is (thrown? Exception (facts/decode-stream
                           (string-record 1 4 "x") ["s" "s" "s" "s"])))
  (is (thrown? Exception (facts/decode-stream
                           (byte-array (concat (string-record 1 0 "ok") [1 2]))
                           (vec (repeat 256 "s"))))))

(deftest bounded-real-fixture
  (when-let [path (System/getenv "JOLT_FACT_FIXTURE")]
    (let [file (java.nio.file.Paths/get path (make-array String 0))
          size (java.nio.file.Files/size file)
          _ (when-not (= 3285 size)
              (throw (ex-info "fixture must be exactly 128 records / 3285 bytes"
                              {:path path :size size})))
          bytes (java.nio.file.Files/readAllBytes file)
          kinds (vec (repeat 256 "s"))
          rows (facts/decode-stream bytes kinds)]
      (is (= 128 (count rows)))
      (is (= {:entity 1 :attribute 27 :value "cast"} (first rows)))
      (is (= {:entity 1083 :attribute 37 :value "LD original title"} (last rows))))))

(defn -main [& _]
  (let [result (run-tests 'full.test-fact-decode)]
    (when (pos? (+ (:fail result) (:error result))) (System/exit 1))))
