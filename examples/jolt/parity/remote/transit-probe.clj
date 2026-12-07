(require '[clojure.java.io :as io] '[datalevin.core :as d])
(import '[java.io DataInputStream DataOutputStream]
        '[java.net Socket])

;; The original Transit header is a format byte and the length including header.
;; This single authentication map contains only Transit strings and keywords.
(let [[port response-file] *command-line-args*
      port (parse-long port)
      payload (.getBytes
                "[\"^ \",\"~:type\",\"~:authentication\",\"~:username\",\"datalevin\",\"~:password\",\"datalevin\"]"
                "UTF-8")]
  (with-open [socket (Socket. "127.0.0.1" port)]
    (.setSoTimeout socket 15000)
    (doto (DataOutputStream. (.getOutputStream socket))
      (.writeByte 1)
      (.writeInt (+ 5 (alength payload)))
      (.write payload)
      (.flush))
    (let [input (DataInputStream. (.getInputStream socket))
          format (.readUnsignedByte input)
          size (.readInt input)]
      (assert (= 2 format))
      (assert (<= 6 size 4096))
      (let [body (byte-array (- size 5))]
        (.readFully input body)
        (when response-file
          (with-open [out (io/output-stream response-file)]
            (.write out body))))
      (prn {:standard-transit-request 1 :jvm-response-format format :frame-bytes size})))
  (try
    (with-open [conn (d/get-conn (str "dtlv://datalevin:datalevin@127.0.0.1:" port "/probe"))]
      (throw (ex-info "Unexpected interoperability" {:unexpected true})))
    (catch Exception e
      (when (:unexpected (ex-data e)) (throw e))
      (prn {:jolt-client :rejected :jvm-peer :pinned :message (ex-message e)}))))
