;; The pivot, threshold and tier rules follow Datalevin's search engine.
;; Copyright (c) Huahai Yang. Distributed under the Eclipse Public License 2.0.
(ns datalevin.jolt.wand
  (:require [datalevin.jolt.ranked-text :as ranked])
  (:import [java.util BitSet]))

(defn- doc-id [candidate] (ffirst (:rows candidate)))
(defn- score [candidate]
  (let [[_ freq norm] (first (:rows candidate))]
    (/ (* (:weight candidate) (ranked/tf freq)) (double norm))))

(defn- pivot [candidates tier threshold]
  (loop [i 0 upper 0.0]
    (let [c (nth candidates i)
          upper (+ upper (:bound c))]
      (if (or (= (inc i) (count candidates)) (and (>= (inc i) tier) (> upper threshold)))
        [i (doc-id c) upper]
        (recur (inc i) upper)))))

(defn- pivot-score [candidates id upper threshold]
  ;; Keep the same floating-point evaluation order as the JVM. Equal exact
  ;; TF-IDF sums can differ by several ULPs after replacing the bounds.
  (loop [i 0 s upper]
    (if (= i (count candidates)) s
      (let [c (nth candidates i)]
        (if (not= id (doc-id c)) s
          (let [next-score (+ (- s (:bound c)) (score c))]
            (when (>= next-score threshold)
              (recur (inc i) next-score))))))))

(defn- skip-to [c id]
  (loop [rows (:rows c)]
    (when-let [row (first rows)]
      (if (< (first row) id) (recur (next rows)) (assoc c :rows rows)))))

(defn- threshold [heap capacity]
  (if (< (dec (count heap)) capacity) -0.1 (first (nth heap 1))))

(defn- last-candidate [c heap capacity]
  (if (<= (:bound c) (threshold heap capacity)) heap
    (reduce (fn [h [id freq norm]]
              (let [s (/ (* (:weight c) (ranked/tf freq)) (double norm))]
                (if (> s (threshold h capacity)) (ranked/insert-hit h [s id] capacity) h)))
            heap (:rows c))))

(defn- tier-heap [candidates tier capacity]
  (loop [candidates candidates heap [nil]]
    (cond
      (< (count candidates) tier) heap
      (= 1 (count candidates)) (last-candidate (first candidates) heap capacity)
      :else
      (let [cs (vec (sort-by doc-id candidates))
            cutoff (threshold heap capacity)
            [at id upper] (pivot cs tier cutoff)]
        (if (= id (doc-id (first cs)))
          (let [s (pivot-score cs id upper cutoff)]
            (recur (into [] (keep #(skip-to % (inc id))) cs)
                   (if s (ranked/insert-hit heap [s id] capacity) heap)))
          (recur (into [] (keep-indexed (fn [i c] (if (< i at) (skip-to c id) c))) cs) heap))))))

(defn- candidates-for [terms tier n taken]
  (let [prefix (min (count terms) (inc (- n tier)))
        union (when (< prefix (count terms))
                (let [bits (BitSet.)]
                  (doseq [term (take prefix terms) [id] ((:postings term))]
                    (.set bits (int id)))
                  bits))]
    (into []
          (keep (fn [term]
                  (let [rows ((:postings term))
                        rows (if (or union (seq taken))
                               (filter (fn [[id]] (and (not (contains? taken id))
                                                       (or (nil? union) (.get ^BitSet union (int id))))) rows)
                               rows)]
                    (when-let [s (seq rows)] (assoc term :rows s)))))
          terms)))

(defn rank
  "Rank a default OR text query from ordered, replayable posting streams.
   Each term supplies :df, a single-precision maximum term weight :mw,
   and a zero-arg :postings function valid inside the caller's snapshot."
  [query-freqs max-doc source top]
  (let [terms (->> query-freqs
                   (keep (fn [[term freq]]
                           (when-let [{:keys [df mw] :as info} (source term)]
                             (let [w (* (ranked/tf freq) (ranked/idf max-doc df))]
                               (assoc info :weight w :bound (* w (double (float mw))))))))
                   (sort-by :df) vec)
        n (count query-freqs)]
    (loop [tier (min n (count terms)) taken #{} out []]
      (let [remaining (- top (count out))]
        (if (or (zero? tier) (zero? remaining)) out
          (let [cs (candidates-for terms tier n taken)
                hits (ranked/drain (tier-heap cs tier remaining))]
            (recur (dec tier) (into taken (map second) hits) (into out hits))))))))
