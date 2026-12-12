(ns datalevin.jolt.ranked-text
  #?(:jank (:include "cmath"))
  (:require [clojure.string :as str]
            #?(:jank [datajolt.search.analyzer :as analyzer])))

(def ^:private stop-words
  #{"a" "an" "and" "are" "as" "at" "be" "but" "by" "for" "if" "in"
    "into" "is" "it" "no" "not" "of" "on" "or" "such" "that" "the" "their"
    "then" "there" "these" "they" "this" "to" "was" "will" "with"})

#?(:jank
   (defn- terms [text] (analyzer/tokens text))
   :default
   (do
     (def ^:private separators
       ;; Character.isWhitespace and the default English punctuation characters.
       #"[\u0009-\u000d\u001c-\u0020\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000:/.;,!=?\"'()\[\]{}|<>&@#^*\\~`]+")

     (defn- normalize-term [^String term]
       (let [out (StringBuilder.)
             n (.length term)]
         (loop [i 0 width 0]
           (when (< width 128)
             (if (= i n)
               (.toString out)
               (let [c (.charAt term i)
                     supplementary? (> (int c) 65535)]
                 ;; The JVM English analyzer lowercases UTF-16 code units; its
                 ;; surrogate halves stay unchanged. Jolt chars expose codepoints.
                 (.append out (if supplementary? c (Character/toLowerCase (char c))))
                 (recur (inc i) (+ width (if supplementary? 2 1)))))))))

     (defn- terms [text]
       (keep normalize-term (str/split text separators)))))

(defn term-frequencies
  "Token frequencies for the default case-insensitive English analyzer."
  [text]
  (frequencies (remove #(or (empty? %) (contains? stop-words %)) (terms text))))

(defn tf [n]
  (+ 1.0 #?(:jank (cpp/std.log10 (cpp/cast cpp/double n))
            :default (Math/log10 (double n)))))

(defn idf [max-doc df]
  #?(:jank (cpp/std.log10 (cpp/cast cpp/double (/ (double max-doc) (double df))))
     :default
     ;; The JVM ratio rounds through DECIMAL64 before conversion to double.
     (Math/log10 (.doubleValue (.divide (java.math.BigDecimal/valueOf (long max-doc))
                                        (java.math.BigDecimal/valueOf (long df))
                                        java.math.MathContext/DECIMAL64)))))

(defn- lesser? [a b]
  (< (first a) (first b)))

(defn- sift-down [heap hit]
  (let [n (count heap)]
    (loop [heap heap i 1]
      (let [left (* 2 i)
            right (inc left)
            child (if (and (< right n) (lesser? (nth heap right) (nth heap left)))
                    right left)]
        (if (and (< child n) (lesser? (nth heap child) hit))
          (recur (assoc heap i (nth heap child)) child)
          (assoc heap i hit))))))

(defn insert-hit [heap hit bound]
  (if (<= (count heap) bound)
    (loop [heap (conj heap hit) i (dec (count heap))]
      (let [parent (quot i 2)]
        (if (and (pos? parent) (lesser? hit (nth heap parent)))
          (recur (assoc heap i (nth heap parent)) parent)
          (assoc heap i hit))))
    (if (lesser? (nth heap 1) hit)
      (sift-down heap hit)
      heap)))

(defn drain [heap]
  (loop [heap heap out ()]
    (case (count heap)
      1 out
      2 (conj out (nth heap 1))
      (recur (sift-down (pop heap) (peek heap))
             (conj out (nth heap 1))))))

(defn- streams [query-frequencies max-doc term-source]
  (into []
        (keep (fn [[term freq]]
                (when-let [{:keys [df postings]} (term-source term)]
                  (when (pos? df)
                    (when-let [rows (seq postings)]
                      [df (* (tf freq) (idf max-doc df)) rows])))))
        query-frequencies))

(defn- collect-hits [streams consume init]
  (loop [streams (vec (sort-by first streams)) acc init]
    (if (empty? streams)
      acc
      (let [id (reduce (fn [least [_ _ rows]]
                         (min least (ffirst rows)))
                       (ffirst (nth (first streams) 2))
                       (rest streams))
            [advanced score tier result-id]
            (reduce (fn [[advanced score tier seen-id] [df weight rows :as stream]]
                      (let [[doc-id freq norm result-id] (first rows)]
                        (if (= doc-id id)
                          [(if-let [remaining (next rows)]
                             (conj advanced [df weight remaining])
                             advanced)
                           (+ score (/ (* weight (tf freq)) norm))
                           (inc tier) (or result-id doc-id)]
                          [(conj advanced stream) score tier seen-id])))
                    [[] 0.0 0 nil]
                    streams)]
        (recur advanced (consume acc tier [score result-id]))))))

(defn rank
  "Rank by matching-term count, then TF-IDF within each tier. term-source
   returns :df and an ordered sequence of [doc-id frequency norm] or
   [doc-id frequency norm result-id] for one term. IDs must be unique per
   term and norm is the count of distinct indexed terms. The caller retains
   the same read snapshot until rank returns, and may be asked to replay
   postings once for the last partial tier. Returns [score result-id] pairs."
  [query-frequencies max-doc term-source {:keys [top offset]
                                         :or {top 10 offset 0}}]
  (let [bound (+ top offset)]
    (if (or (zero? top) (zero? max-doc))
      []
      (let [open-streams #(streams query-frequencies max-doc term-source)
            tiers (count query-frequencies)
            hits (collect-hits (open-streams)
                               (fn [tiers tier hit]
                                 (update tiers tier insert-hit hit bound))
                               (zipmap (range 1 (inc tiers)) (repeat [nil])))
            window
            (loop [tier tiers out []]
              (let [remaining (- bound (count out))]
                (if (and (pos? tier) (pos? remaining))
                  (let [heap (get hits tier)
                        heap (if (<= (dec (count heap)) remaining)
                               heap
                               (collect-hits (open-streams)
                                             (fn [heap hits hit]
                                               (if (= hits tier)
                                                 (insert-hit heap hit remaining)
                                                 heap))
                                             [nil]))]
                    (recur (dec tier) (into out (drain heap))))
                  out)))]
        (into [] (comp (drop offset) (take top)) window)))))
