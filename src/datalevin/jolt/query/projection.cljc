(ns datalevin.jolt.query.projection
  "Compute find expressions and HAVING over a distinct aggregate basis."
  (:require [datalevin.jolt.aggregate :as aggregate]
            [datalevin.parser :as p]))

(def ^:dynamic *pull* nil)

(def ^:private scalar
  {'+ + '- - '* * '/ / 'pos? pos? 'neg? neg? 'zero? zero?
   '= = 'not= not= '< < '<= <= '> > '>= >= 'abs abs 'inc inc 'dec dec})

(defn- children [el]
  (cond (p/find-expr? el) (mapcat children (:args el))
        (p/pull? el) [(:variable el)]
        (instance? datalevin.parser.Constant el) []
        :else [el]))

(defn- call [el readers]
  (let [sym (get-in el [:fn :symbol])
        f (get scalar sym)]
    (when-not f (throw (ex-info "Unsupported find or HAVING function" {:function sym})))
    (fn [row] (apply f (map #(% row) readers)))))

(defn- project [el index inputs]
  (cond
    (p/find-expr? el) (call el (mapv #(project % index inputs) (:args el)))
    (p/pull? el)
    (let [i (index (:variable el))
          pattern (:pattern el)
          spec (if (instance? datalevin.parser.Constant pattern) (:value pattern) (get inputs (:symbol pattern)))]
      (when-not (and *pull* (= '$ (get-in el [:source :symbol])) (sequential? spec))
        (throw (ex-info "Expected a pull pattern and the default database source" {:element el})))
      (fn [row] (*pull* spec (nth row i))))
    (instance? datalevin.parser.Constant el) (constantly (:value el))
    :else (let [i (index el)] (fn [row] (nth row i)))))

(defn prepare [elements with-vars having inputs]
  (let [leaves (vec (distinct (mapcat children elements)))
        grouped (aggregate/prepare leaves with-vars)
        slots (zipmap leaves (range))
        readers (mapv #(project % slots inputs) elements)
        output-slots (zipmap elements (range))
        predicates (mapv (fn [pred]
                           (call pred (mapv (fn [el]
                                              (if (instance? datalevin.parser.Constant el)
                                                (constantly (:value el))
                                                (let [i (output-slots el)]
                                                  (if (nil? i) (constantly nil) #(nth % i)))))
                                            (:args pred)))) having)]
    {:collect (:collect grouped)
     :finish (fn [seen]
               (into [] (comp (map (fn [tuple] (mapv #(% tuple) readers)))
                              (filter (fn [row] (every? #(% row) predicates))))
                     ((:finish grouped) seen)))}))
