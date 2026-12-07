(ns datalevin.jolt.kv-codec
  "Datalevin scalar key encodings and the Nippy 3.9 data values used by the KV workloads."
  (:import [java.io ByteArrayInputStream ByteArrayOutputStream DataInputStream DataOutputStream]
           [java.util Date UUID]))

(defn- utf8 [^String s] (.getBytes s "UTF-8"))
(defn- text [bs] (String. ^bytes bs "UTF-8"))

;; Nippy assigns independent tags to empty, byte-, short- and int-sized values.
(def ^:private sizes
  {:string [34 96 16 13] :bytes [53 7 15 2]
   :keyword [nil 106 85 nil] :symbol [nil 56 86 nil]
   :vector [17 97 69 21] :set [18 98 32 23] :map [19 99 33 30]
   :list [35 36 54 20] :seq [37 38 39 24]})
(def ^:private unsigned-small #{:string :vector :set :map})
(def ^:private sized-tags
  (into {} (for [[kind tags] sizes [width tag] (map vector [0 1 2 4] tags) :when tag]
             [tag [kind width]])))

(defn- write-size! [^DataOutputStream out kind n]
  (let [[empty-tag small medium large] (sizes kind)
        unsigned? (unsigned-small kind)]
    (cond
      (and (zero? n) empty-tag) (.writeByte out empty-tag)
      (<= n (if unsigned? 255 127))
      (do (.writeByte out small) (.writeByte out (if unsigned? (bit-xor n 128) n)))
      (<= n 32767) (do (.writeByte out medium) (.writeShort out n))
      large (do (.writeByte out large) (.writeInt out n))
      :else (throw (ex-info "Nippy name exceeds its encoded length limit" {:type kind :length n})))))

(defn- write-long! [^DataOutputStream out n]
  (if (or (zero? n) (< n -4294967295) (> n 4294967295))
    (if (zero? n) (.writeByte out 0) (do (.writeByte out 43) (.writeLong out n)))
    (let [negative? (neg? n) magnitude (if negative? (- n) n)]
      (cond
        (<= magnitude 255)
        (do (.writeByte out (if negative? 93 87)) (.writeByte out (bit-xor magnitude 128)))
        (<= magnitude 65535)
        (do (.writeByte out (if negative? 94 88)) (.writeShort out (bit-xor magnitude 32768)))
        :else
        (do (.writeByte out (if negative? 95 89))
            (.writeInt out (unchecked-int (bit-xor magnitude 2147483648))))))))

(defn- write-data! [^DataOutputStream out x]
  (cond
    (nil? x) (.writeByte out 3)
    (boolean? x) (.writeByte out (if x 8 9))
    (integer? x) (write-long! out (long x))
    (instance? Float x) (do (.writeByte out 60) (.writeFloat out x))
    (instance? Double x) (if (zero? x) (.writeByte out 55)
                             (do (.writeByte out 61) (.writeDouble out x)))
    (instance? Date x) (do (.writeByte out 90) (.writeLong out (.getTime ^Date x)))
    (instance? UUID x) (do (.writeByte out 91)
                           (.writeLong out (.getMostSignificantBits ^UUID x))
                           (.writeLong out (.getLeastSignificantBits ^UUID x)))
    (or (string? x) (bytes? x) (keyword? x) (symbol? x))
    (let [kind (cond (bytes? x) :bytes (string? x) :string (keyword? x) :keyword :else :symbol)
          bs (case kind :bytes x :keyword (utf8 (subs (str x) 1)) (utf8 (str x)))]
      (write-size! out kind (alength ^bytes bs))
      (.write out ^bytes bs))
    (or (map? x) (vector? x) (set? x) (sequential? x))
    (let [kind (cond (map? x) :map (set? x) :set (vector? x) :vector (list? x) :list :else :seq)]
      (write-size! out kind (count x))
      (if (= kind :map)
        (doseq [[k v] x] (write-data! out k) (write-data! out v))
        (doseq [v x] (write-data! out v))))
    :else (throw (ex-info "Unsupported KV data value" {:class (type x)}))))

(defn- take-bytes [^DataInputStream in n]
  (when-not (<= 0 n (.available in))
    (throw (ex-info "Truncated KV value" {:length n :available (.available in)})))
  (let [bs (byte-array n)] (.readFully in bs) bs))

(declare read-data)
(defn- read-sized [^DataInputStream in kind n]
  (when-not (<= 0 n (.available in))
    (throw (ex-info "Invalid Nippy length" {:type kind :length n})))
  (case kind
    :string (text (take-bytes in n))
    :keyword (keyword (text (take-bytes in n)))
    :symbol (symbol (text (take-bytes in n)))
    :bytes (take-bytes in n)
    :map (loop [i 0 m {}] (if (= i n) m (let [k (read-data in) v (read-data in)]
                                            (recur (inc i) (assoc m k v)))))
    (let [values (mapv (fn [_] (read-data in)) (range n))]
      (case kind :vector values :set (set values) :list (apply list values)
            :seq (or (seq values) '())))))

(defn- read-data [^DataInputStream in]
  (let [tag (.readUnsignedByte in)]
    (if-let [[kind width] (sized-tags tag)]
      (let [n (case width 0 0 1 (bit-xor (.readUnsignedByte in) (if (unsigned-small kind) 128 0))
                          2 (.readUnsignedShort in) 4 (.readInt in))]
        (read-sized in kind n))
      (case tag
        3 nil 8 true 9 false 0 0 40 (.readByte in) 41 (.readShort in) 42 (.readInt in) 43 (.readLong in)
        (87 88 89 93 94 95)
        (let [magnitude (case tag
                          (87 93) (bit-xor (.readUnsignedByte in) 128)
                          (88 94) (bit-xor (.readUnsignedShort in) 32768)
                          (bit-and (bit-xor (.readInt in) 2147483648) 4294967295))]
          (if (>= tag 93) (- magnitude) magnitude))
        55 0.0 60 (.readFloat in) 61 (.readDouble in)
        90 (Date. (.readLong in)) 91 (UUID. (.readLong in) (.readLong in))
        113 (read-sized in :vector 2) 114 (read-sized in :vector 3)
        (throw (ex-info "Unsupported Nippy value tag" {:tag tag}))))))

(defn- ordered-float [x]
  (when (Float/isNaN x) (throw (ex-info "Cannot index NaN" {})))
  (let [bits (Float/floatToIntBits (float (if (zero? x) 0 x)))]
    (unchecked-int (if (neg? x) (bit-not bits) (bit-xor bits Integer/MIN_VALUE)))))

(defn- ordered-double [x]
  (when (Double/isNaN x) (throw (ex-info "Cannot index NaN" {})))
  (let [bits (Double/doubleToLongBits (if (zero? x) 0.0 x))]
    (if (neg? x) (bit-not bits) (bit-xor bits Long/MIN_VALUE))))

(defn encode [typ x]
  (let [bytes (ByteArrayOutputStream.)
        out (DataOutputStream. bytes)]
    (case typ
      :data (write-data! out x)
      :byte (.writeByte out (byte x))
      :short (.writeShort out (short x))
      :int (.writeInt out (int x))
      :id (.writeLong out (long x))
      :long (do (.writeByte out (if (neg? x) 192 193)) (.writeLong out (long x)))
      :float (do (.writeByte out 245) (.writeInt out (ordered-float (float x))))
      :double (do (.writeByte out 246) (.writeLong out (ordered-double (double x))))
      :instant (do (.writeByte out 247) (.writeLong out (bit-xor (.getTime ^Date x) Long/MIN_VALUE)))
      :uuid (do (.writeByte out 249) (.writeLong out (.getMostSignificantBits ^UUID x))
                (.writeLong out (.getLeastSignificantBits ^UUID x)))
      :string (do (.writeByte out 250) (.write out ^bytes (utf8 x)))
      (:keyword :symbol) (do (.writeByte out (if (= typ :keyword) 251 252))
                             (.write out ^bytes (utf8 (str (namespace x) "\u0000" (name x)))))
      :boolean (do (.writeByte out 253) (.writeByte out (case x true 2 false 1)))
      :bytes (do (.writeByte out 254) (.write out ^bytes x))
      :raw (.write out ^bytes x)
      (throw (ex-info "Unsupported KV encoding" {:type typ})))
    (.toByteArray bytes)))

(defn decode [typ bs]
  (let [in (DataInputStream. (ByteArrayInputStream. bs))]
    (when (#{:long :float :double :instant :uuid :string :keyword :symbol :boolean :bytes} typ)
      (.readUnsignedByte in))
    (let [value
          (case typ
            :data (read-data in)
            :byte (.readByte in) :short (.readShort in) :int (.readInt in) (:long :id) (.readLong in)
            :float (let [bits (.readInt in)]
                     (Float/intBitsToFloat (unchecked-int (if (neg? bits) (bit-xor bits Integer/MIN_VALUE) (bit-not bits)))))
            :double (let [bits (.readLong in)]
                      (Double/longBitsToDouble (if (neg? bits) (bit-xor bits Long/MIN_VALUE) (bit-not bits))))
            :instant (Date. (bit-xor (.readLong in) Long/MIN_VALUE))
            :uuid (UUID. (.readLong in) (.readLong in))
            :string (text (take-bytes in (.available in)))
            (:keyword :symbol)
            (let [s (text (take-bytes in (.available in))) i (.indexOf ^String s "\u0000")
                  ctor (if (= typ :keyword) keyword symbol)]
              (when (neg? i) (throw (ex-info "Invalid namespaced KV value" {:type typ})))
              (ctor (when (pos? i) (subs s 0 i)) (subs s (inc i))))
            :boolean (case (.readUnsignedByte in) 1 false 2 true)
            (:bytes :raw) (take-bytes in (.available in))
            (throw (ex-info "Unsupported KV decoding" {:type typ})))]
      (when-not (zero? (.available in)) (throw (ex-info "Trailing bytes in KV value" {:type typ})))
      value)))


(defn- scalar-length [^DataInputStream in tag [empty-tag small medium large]]
  (cond
    (= tag empty-tag) 0
    (= tag small) (when (>= (.available in) 1) (bit-xor (.readUnsignedByte in) 128))
    (= tag medium) (when (>= (.available in) 2) (.readUnsignedShort in))
    (= tag large) (when (>= (.available in) 4) (.readInt in))))

(defn read-string-vector
  "Read or validate a bounded slice containing only a vector of Nippy strings.
   Validation returns true for a complete match. Other Nippy types return nil."
  [^bytes bytes offset length materialize?]
  (when (pos? length)
    (let [in (DataInputStream. (ByteArrayInputStream. bytes (int offset) (int length)))
          vector-tags (sizes :vector)
          string-tags (sizes :string)
          n (scalar-length in (.readUnsignedByte in) vector-tags)
          end (+ offset length)]
      (when (and n (<= 0 n (.available in)))
        (loop [left n values (when materialize? (transient []))]
          (if (zero? left)
            (when (zero? (.available in))
              (if materialize? (persistent! values) true))
            (when (pos? (.available in))
              (let [size (scalar-length in (.readUnsignedByte in) string-tags)
                    remaining (.available in)]
                (when (and size (<= 0 size remaining))
                  (.skipBytes in size)
                  (recur (dec left)
                         (if materialize?
                           (conj! values (String. bytes (int (- end remaining)) (int size) "UTF-8"))
                           values)))))))))))
