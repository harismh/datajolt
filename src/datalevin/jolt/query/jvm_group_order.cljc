(ns datalevin.jolt.query.jvm-group-order
  "Compatibility for ordinary JVM aggregate groups with multi-long keys.")

(def ^:private max-compatible-groups 8192)

(defn- word [value] (bit-and value 0xffffffff))

(defn- multiply [a b]
  (word (* (long (unchecked-int a)) (long (unchecked-int b)))))

(defn- rotate [value distance]
  (bit-or (word (bit-shift-left value distance))
          (bit-shift-right value (- 32 distance))))

(defn- xor-shift [value distance]
  (bit-xor value (bit-shift-right value distance)))

(defn- group-hash [key]
  ;; JVM ArrayUtil first hashes the individual longs with FNV. A native
  ;; boxed long's hash is the XOR of its two 32-bit halves.
  (let [hash (reduce (fn [h x]
                       (let [long-hash (word (bit-xor x (bit-shift-right x 32)))]
                         (multiply (bit-xor h long-hash) 16777619)))
                     0x811c9dc5 key)
        mixed (multiply (rotate (multiply hash 0xcc9e2d51) 15) 0x1b873593)
        combined (word (+ (multiply (rotate mixed 13) 5) 0xe6546b64))
        sized (bit-xor combined (count key))
        first-mix (multiply (xor-shift sized 16) 0x85ebca6b)
        second-mix (multiply (xor-shift first-mix 13) 0xc2b2ae35)
        murmur (xor-shift second-mix 16)
        spread (bit-xor murmur (bit-shift-right murmur 20) (bit-shift-right murmur 12))]
    ;; Eclipse UnifiedMapWithHashingStrategy uses these two spreads.
    (bit-xor spread (bit-shift-right spread 7) (bit-shift-right spread 4))))

(defn- add-key [buckets [hash :as entry]]
  (let [bucket (bit-and hash (dec (count buckets)))]
    (update buckets bucket (fnil conj []) entry)))

(defn- empty-buckets [size]
  (vec (repeat size nil)))

(defn- compatible-key? [key]
  (and (<= 2 (count key)) (every? #(instance? Long %) key)))

(defn- ordered-keys [encounter]
  (let [[buckets _]
        (reduce (fn [[buckets n] key]
                  (let [buckets (add-key buckets [(group-hash key) key])
                        size (count buckets)
                        n (inc n)]
                    [(if (> n (quot (* 3 size) 4))
                       ;; Reinsert in old bucket order and preserve each chain
                       ;; before continuing with subsequent encountered keys.
                       (reduce add-key (empty-buckets (* 2 size)) (mapcat identity buckets))
                       buckets)
                     n]))
                [(empty-buckets 16) 0] encounter)]
    (map second (mapcat identity buckets))))

(defn entries [groups encounter]
  (if (and (<= 2 (count groups) max-compatible-groups)
           (every? compatible-key? (keys groups)))
    (map #(find groups %) (ordered-keys (distinct encounter)))
    groups))
