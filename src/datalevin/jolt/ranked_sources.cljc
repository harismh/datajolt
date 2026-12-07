(ns datalevin.jolt.ranked-sources
  (:require [datalevin.jolt.ranked-text :as text]))

(defn rank-materialized-text [facts {:keys [ordinals max-doc]} query opts]
  (let [postings
        (reduce (fn [index [eid _ value]]
                  (let [terms (text/term-frequencies value)]
                    (if-let [doc (get ordinals eid)]
                      (reduce-kv (fn [out term freq]
                                   (update out term (fnil conj []) [doc freq (count terms) eid]))
                                 index terms)
                      index)))
                {} facts)]
    (text/rank (text/term-frequencies query) (or max-doc 0)
               #(when-let [rows (get postings %)] {:df (count rows) :postings (sort-by first rows)})
               opts)))

(defn vector-components [input dimensions]
  (let [values (try (mapv #(double (float %)) input)
                    (catch Exception _ nil))]
    (when-not (and (= (count values) dimensions)
                   (every? #(Double/isFinite %) values))
      (throw (ex-info "Invalid vector dimensions or components"
                      {:dimensions dimensions :query input})))
    values))

(defn- squared-l2 [xs ys]
  (double (float (reduce + 0.0 (map (fn [x y] (let [d (- x y)] (* d d))) xs ys)))))

(defn rank-vector [facts vector {:keys [top]}]
  (into []
        (take top)
        (sort-by identity (map (fn [[eid _ v]] [(squared-l2 vector v) eid]) facts))))

(defn request-options [op opts]
  (let [vector? (= op 'vec-neighbors)
        filter-key (if vector? :vec-filter :doc-filter)
        score-display (if vector? :refs+dists :refs+scores)
        {:keys [display top offset limit] :or {display :refs top 10 offset 0}} opts
        limit (or limit top)
        f (get opts filter-key)]
    (when-not (and (or (nil? opts) (map? opts))
                   (every? (if vector? #{:display :top filter-key} #{:display :top :offset :limit filter-key}) (keys opts))
                   (#{:refs score-display} display)
                   (integer? limit) (<= 0 limit Integer/MAX_VALUE)
                   (integer? offset) (<= 0 offset Integer/MAX_VALUE)
                   (or (nil? f) (ifn? f)))
      (throw (ex-info "Unsupported ranked search options" {:operator op :options opts})))
    {:display display :score? (= display score-display) :top limit :offset offset :filter f}))
