(ns datalevin.jolt.inputs
  (:require [datalevin.parser :as p]))

(defn- invalid [binding value]
  (throw (ex-info "Value does not match query input binding" {:binding (p/source binding) :value value})))

(defn- bindings [binding]
  (cond
    (instance? datalevin.parser.BindScalar binding)
    (let [v (:variable binding)]
      (if (instance? datalevin.parser.Variable v) #{(:symbol v)} (invalid binding v)))
    (instance? datalevin.parser.BindIgnore binding) #{}
    (instance? datalevin.parser.BindColl binding) (bindings (:binding binding))
    (instance? datalevin.parser.BindTuple binding) (into #{} (mapcat bindings) (:bindings binding))
    :else (invalid binding nil)))

(defn- expand [row binding input]
  (cond
    (instance? datalevin.parser.BindScalar binding)
    (let [v (:symbol (:variable binding))]
      (if (contains? row v) (when (= (row v) input) [row]) [(assoc row v input)]))

    (instance? datalevin.parser.BindIgnore binding) [row]

    (instance? datalevin.parser.BindColl binding)
    (if (seqable? input)
      (mapcat #(expand row (:binding binding) %) input)
      (invalid binding input))

    (instance? datalevin.parser.BindTuple binding)
    (let [parts (:bindings binding)]
      (when-not (and (sequential? input) (<= (count parts) (count input)))
        (invalid binding input))
      (reduce (fn [rows [part v]] (mapcat #(expand % part v) rows))
              [row] (map vector parts input)))

    :else (invalid binding input)))

(defn prepare [qin args]
  (let [source (first qin)
        arguments (vec (next qin))
        rules? (instance? datalevin.parser.RulesVar (:variable (first arguments)))
        params (if rules? (subvec arguments 1) arguments)
        values (if rules? (rest args) args)
        input-vars (into #{} (mapcat bindings) params)]
    (when-not (and (instance? datalevin.parser.BindScalar source)
                   (= '$ (:symbol (:variable source)))
                   (= (count arguments) (count args)))
      (throw (ex-info "Expected $ followed by the declared query inputs" {:inputs (mapv p/source qin)})))
    {:rules (when rules? (first args))
     :variables input-vars
     :scalars (into {} (keep (fn [[param v]]
                               (when (instance? datalevin.parser.BindScalar param)
                                 [(:symbol (:variable param)) v]))) (map vector params values))
     :rows (reduce (fn [rows [param value]] (mapcat #(expand % param value) rows))
                   [{}] (map vector params values))}))
