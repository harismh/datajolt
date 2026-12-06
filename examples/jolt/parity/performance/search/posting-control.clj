(ns search-posting-control
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [datalevin.core :as d]
            [datalevin.jolt.kv-codec :as codec]
            [datalevin.jolt.lmdb :as lmdb]
            [datalevin.jolt.search])
  (:import [java.util HashMap HashSet LinkedHashMap]))

(def block-limit 4096)
(def triple-limit 65536)

(defn- key-id [key]
  (codec/decode :id key))

(defn- posting-reader [decode]
  (fn rows [txn start end]
    (lazy-seq
      (when-let [[key bytes] (lmdb/reduce-bytes txn true start false end true
                                (fn [_ k v] (reduced [k v])) nil)]
        (concat (decode key bytes) (rows txn key end))))))

(defn- cache-method [decode observed]
  (let [entries (LinkedHashMap. 64 0.75 true)
        retained (volatile! 0)
        bumps (when observed
                (fn [key amount] (vswap! observed update key (fnil + 0) amount)))]
    (fn [key bytes]
      (let [id (key-id key)
            payload (alength ^bytes bytes)]
        (if-let [block (.get entries id)]
          (do (when bumps (bumps :hits 1) (bumps :hit-encoded-bytes payload))
              block)
          (let [block (decode bytes)
                n (count block)]
            (when bumps (bumps :misses 1) (bumps :miss-encoded-bytes payload))
            (when (<= n triple-limit)
              (while (or (>= (.size entries) block-limit) (> (+ @retained n) triple-limit))
                (let [old (.next (.iterator (.keySet entries)))
                      evicted (.remove entries old)]
                  (vswap! retained - (count evicted))
                  (when bumps (bumps :evictions 1))))
              (.put entries id block)
              (vswap! retained + n)
              (when bumps
                (vswap! observed update :peak-triples (fnil max 0) @retained)
                (vswap! observed update :peak-blocks (fnil max 0) (.size entries))))
            block))))))

(defn- count-reads-method [decode current seen cross metrics]
  (fn [key bytes]
    (let [id (key-id key)
          n (alength ^bytes bytes)
          prior (.get seen id)
          query @current]
      (vswap! metrics update :total-blocks (fnil inc 0))
      (vswap! metrics update :total-bytes (fnil + 0) n)
      (if prior
        (when-not (= prior query)
          (.add cross id)
          (vswap! metrics update :differing-from-first-query-reads (fnil inc 0)))
        (do (.put seen id query)
            (vswap! metrics update :distinct-bytes (fnil + 0) n)))
      (decode bytes))))

(defn- inputs [path parse]
  (with-open [r (io/reader path)]
    (mapv parse (line-seq r))))

(defn- canonical [rows]
  (vec rows))

(defn- trial [engine queries current]
  (let [begin (System/nanoTime)
        answers (if current
                  (mapv (fn [q] (vreset! current q) (canonical (d/search engine q))) queries)
                  (mapv #(canonical (d/search engine %)) queries))]
    {:answers answers :ms (/ (- (System/nanoTime) begin) 1e6)}))

(defn run-control! [directory query-path oracle-path output phases]
  (let [queries (inputs query-path identity)
        oracle (inputs oracle-path edn/read-string)
        posting-var (ns-resolve 'datalevin.jolt.search 'posting-rows)
        decode @(ns-resolve 'datalevin.jolt.search 'block-rows)]
    (assert (= 40000 (count queries) (count oracle)))
    (with-open [db (d/open-kv directory)]
      (let [engine (d/new-search-engine db)]
        (assert (= 3344 (d/doc-count engine)))
        (doseq [phase phases]
          (let [metrics (volatile! {})
                reuse? (= phase :reuse)
                cache-count? (= phase :cache-count)
                cache? (or cache-count? (= phase :cache))
                seen (when reuse? (HashMap.))
                cross (when reuse? (HashSet.))
                current (when reuse? (volatile! nil))
                handler (cond reuse? (count-reads-method decode current seen cross metrics)
                              cache? (cache-method decode (when cache-count? metrics)))
                {:keys [answers ms]}
                (if handler (with-redefs-fn {posting-var (posting-reader handler)}
                              #(trial engine queries current))
                            (trial engine queries nil))
                _ (when-not (= oracle answers)
                    (throw (ex-info "Ordered URL vector differs from the original JVM"
                                    {:index (first (keep-indexed (fn [i v] (when-not (= v (nth oracle i)) i))
                                                                  answers))})))
                counts (cond-> @metrics
                         reuse? (assoc :distinct-blocks (.size seen)
                                       :blocks-reused-across-distinct-query-text (.size cross)
                                       :decoded-triples (quot (:total-bytes @metrics) 12)
                                       :distinct-decoded-triples (quot (:distinct-bytes @metrics) 12))
                         cache-count? (assoc :decoded-triples-on-miss (quot (:miss-encoded-bytes @metrics) 12)
                                             :avoided-decoded-triples (quot (:hit-encoded-bytes @metrics) 12)))
                receipt {:phase phase :ms ms :queries (count queries) :distinct-query-text (count (set queries))
                         :exact-ordered-vectors true :counts counts
                         :limits (when cache? {:blocks block-limit :triples triple-limit})}]
            (spit output (str (pr-str receipt) "\n") :append true)
            (prn receipt)
            (flush)))))))
