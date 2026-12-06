(ns datalevin.jolt.wal-frame
  "Length-delimited, checksummed physical redo records for the Jolt store."
  (:import [java.io ByteArrayInputStream ByteArrayOutputStream DataInputStream DataOutputStream RandomAccessFile]
           [java.util.zip CRC32]))

(def ^:private magic 0x444a5731) ; DJW1
(def ^:private header-size 16)

(defn recording [lsn]
  (let [buf (ByteArrayOutputStream.)
        out (DataOutputStream. buf)]
    (.writeLong out lsn)
    [buf out]))

(defn checkpoint [lsn]
  (let [[buf out] (recording lsn)]
    (.writeByte out 0)
    (.toByteArray buf)))

(defn checkpoint? [bytes]
  (and (= 9 (alength bytes)) (zero? (aget bytes 8))))

(defn- write-bytes! [^DataOutputStream out bytes]
  (.writeInt out (alength bytes))
  (.write out bytes 0 (alength bytes)))

(defn record! [^DataOutputStream out op name k v]
  (.writeByte out (case op :put 1 :del 2 :create 3 :clear 4 :drop 5))
  (.writeUTF out (or name ""))
  (case op
    :put (do (write-bytes! out k) (write-bytes! out v))
    :del (write-bytes! out k)
    :create (.writeInt out k)
    nil))

(defn- read-bytes! [^DataInputStream in]
  (let [n (.readInt in)]
    (when-not (<= 0 n (.available in))
      (throw (ex-info "Invalid binary field in journal record" {:length n})))
    (let [bytes (byte-array n)] (.readFully in bytes) bytes)))

(defn visit! [bytes f]
  (with-open [in (DataInputStream. (ByteArrayInputStream. bytes))]
    (let [lsn (.readLong in)]
      (loop []
        (when (pos? (.available in))
          (let [op (.readUnsignedByte in)
                s (.readUTF in)
                name (when (seq s) s)]
            (case op
              1 (f :put name (read-bytes! in) (read-bytes! in))
              2 (f :del name (read-bytes! in) nil)
              3 (f :create name (.readInt in) nil)
              4 (f :clear name nil nil)
              5 (f :drop name nil nil)
              (throw (ex-info "Unknown journal operation" {:lsn lsn :op op}))))
          (recur)))
      lsn)))

(defn- checksum [bytes]
  (let [crc (CRC32.)]
    (.update crc bytes 0 (alength bytes))
    (unchecked-int (.getValue crc))))

(defn header [bytes]
  (let [n (alength bytes)
        buf (ByteArrayOutputStream. header-size)
        out (DataOutputStream. buf)]
    (.writeInt out magic)
    (.writeInt out n)
    (.writeInt out (unchecked-int (bit-not n)))
    (.writeInt out (checksum bytes))
    (.toByteArray buf)))

(defn read-frame
  "Read one record, returning :end or :torn for a physically incomplete tail."
  [^RandomAccessFile input]
  (let [offset (.getFilePointer input)
        remaining (- (.length input) offset)]
    (cond
      (zero? remaining) :end
      (< remaining header-size) :torn
      :else
      (let [tag (.readInt input)
            n (.readInt input)
            complement (.readInt input)
            expected (.readInt input)]
        (when-not (and (= magic tag) (<= 8 n) (= (bit-not n) complement))
          (throw (ex-info "Invalid journal frame header" {:offset offset})))
        (if (> n (- remaining header-size)) :torn
            (let [bytes (byte-array n)]
              (.readFully input bytes)
              (when-not (= expected (checksum bytes))
                (throw (ex-info "Journal checksum mismatch" {:offset offset})))
              (with-open [in (DataInputStream. (ByteArrayInputStream. bytes))]
                [(.readLong in) bytes])))))))
