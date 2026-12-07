(ns datalevin.jolt.expressions
  "Allowlisted scalar expressions for the embedded query evaluator."
  (:require [datalevin.jolt.ave :as ave]
            #?(:jolt [datalevin.jolt.like :as native-like])
            [datalevin.parser :as p]))

(defn- invalid [message data]
  (throw (ex-info message data)))

(defn- scalar-kind [x]
  (cond
    (number? x) ":number"
    (boolean? x) "class java.lang.Boolean"
    (char? x) "class java.lang.Character"
    (string? x) "class java.lang.String"
    (keyword? x) "class clojure.lang.Keyword"
    (symbol? x) "class clojure.lang.Symbol"))

(defn- ordered-compare [x y]
  (if (or (nil? x) (nil? y) (= (type x) (type y)) (and (number? x) (number? y)))
    (compare x y)
    (let [left (scalar-kind x)
          right (scalar-kind y)]
      ;; Datalevin orders unlike scalar kinds by their canonical JVM class names.
      (if (and left right)
        (compare left right)
        (invalid "Unsupported Jolt query comparison types" {:values [x y]})))))

(defn- ordered [test]
  (fn
    ([_] true)
    ([x y] (test (ordered-compare x y)))
    ([x y & more]
     (and (test (ordered-compare x y))
          (loop [left y values more]
            (if-let [values (seq values)]
              (and (test (ordered-compare left (first values)))
                   (recur (first values) (next values)))
              true))))))

(defn- truth-and [& args]
  (reduce (fn [_ value] (if value value (reduced value))) true args))

(defn- truth-or [& args]
  (reduce (fn [_ value] (if value (reduced value) value)) nil args))

(defn- membership [input coll negate?]
  (when-not (and (coll? coll) (not (map? coll)))
    (invalid "in expects a collection" {:collection coll}))
  (let [value ((set coll) input)]
    (if negate? (not value) value)))

(defn- in
  ([input coll] (membership input coll false))
  ([input coll negate?] (membership input coll negate?)))

(defn- not-in [input coll]
  (membership input coll true))

(defn- like-tokens [pattern escape]
  (loop [chars (seq pattern) tokens []]
    (if-let [ch (first chars)]
      (cond
        (= ch escape)
        (if-let [escaped (second chars)]
          (do
            (when-not (or (= escaped \%) (= escaped \_) (= escaped escape))
              (invalid "Can only escape %, _, and the escape character in a LIKE pattern"
                       {:pattern pattern :character escaped}))
            (recur (nnext chars) (conj tokens escaped)))
          tokens)

        (= ch \%) (recur (next chars) (if (= :many (peek tokens)) tokens (conj tokens :many)))
        (= ch \_) (recur (next chars) (conj tokens :one))
        :else (recur (next chars) (conj tokens ch)))
      tokens)))

(defn- wildcard-match? [tokens text]
  (let [chars (vec text)
        n (count chars)
        m (count tokens)]
    (loop [i 0 j 0 checkpoint nil retry 0]
      (if (= i n)
        (every? #(= :many %) (subvec tokens j))
        (let [token (get tokens j)]
          (cond
            (or (= token :one) (= token (nth chars i))) (recur (inc i) (inc j) checkpoint retry)
            (= token :many) (recur i (inc j) j i)
            (some? checkpoint) (recur (inc retry) (inc checkpoint) checkpoint (inc retry))
            :else false))))))

(defn- compile-segments [tokens lead? tail?]
  (when-not (some #{:one} tokens)
    (let [parts (->> tokens
                     (partition-by #(= :many %))
                     (remove #(= :many (first %)))
                     (mapv #(apply str %)))
          ^String prefix (when-not lead? (first parts))
          ^String suffix (when-not tail? (peek parts))
          start (if prefix (.length prefix) 0)
          tail-size (if suffix (.length suffix) 0)
          middle (subvec parts (if prefix 1 0) (if suffix (dec (count parts)) (count parts)))
          lengths (mapv (fn [^String s] (.length s)) middle)
          n (count middle)]
      (fn [^String text]
        (let [end (- (.length text) tail-size)]
          (and (<= start end)
               (or (nil? prefix) (.startsWith text prefix))
               (or (nil? suffix) (.endsWith text suffix))
               (loop [i 0 from start]
                 (if (= i n)
                   true
                   (let [^String segment (nth middle i)
                         found (.indexOf text segment from)
                         next-from (+ found (nth lengths i))]
                     (and (not (neg? found)) (<= next-from end)
                          (recur (inc i) next-from)))))))))))

(defn- compile-compound [tokens lead? tail?]
  (or (compile-segments tokens lead? tail?)
      #?(:jolt (native-like/compile-ascii-compound tokens) :clj nil)))

(defn- compile-like [pattern options compile-compound]
  (let [escape (:escape options \!)]
    (when-not (and (string? pattern) (char? escape))
      (invalid "LIKE expects a string pattern and a character escape"
               {:pattern pattern :escape escape}))
    (let [tokens (like-tokens pattern escape)
          lead? (= :many (first tokens))
          tail? (= :many (peek tokens))
          start (if lead? 1 0)
          end (if (and tail? (< start (count tokens))) (dec (count tokens)) (count tokens))
          middle (subvec tokens start end)
          literal (when (every? char? middle) (apply str middle))
          match? (if (some? literal)
                   (cond
                     (and lead? tail?) #(.contains ^String % literal)
                     lead? #(.endsWith ^String % literal)
                     tail? #(.startsWith ^String % literal)
                     :else #(= literal %))
                   (or (when compile-compound (compile-compound tokens lead? tail?))
                       (partial wildcard-match? tokens)))]
      (fn [text]
        (when-not (string? text)
          (invalid "LIKE expects a string input" {:input text}))
        (match? text)))))

(defn- like
  ([text pattern] (like text pattern nil))
  ([text pattern options] ((compile-like pattern options nil) text)))

(defn- not-like
  ([text pattern] (not (like text pattern)))
  ([text pattern options] (not (like text pattern options))))

(defn- entity-facts [probe e a]
  (when-not (and (integer? e) (<= 0 e Long/MAX_VALUE))
    (invalid "Expected a numeric entity ID" {:entity e}))
  (when-not (keyword? a)
    (invalid "Expected a keyword attribute" {:attribute a}))
  (probe e a nil))

(defn- missing? [probe e a]
  (empty? (entity-facts probe e a)))

(defn- stored-value-key [v]
  (cond
    (integer? v) (ave/value-key :db.type/long v)
    (double? v) (ave/value-key :db.type/double v)
    (instance? java.util.Date v) (ave/value-key :db.type/instant v)
    (string? v) (ave/value-key :db.type/string v)
    (keyword? v) (ave/value-key :db.type/keyword v)
    :else (ave/value-key :db.type/boolean v)))

(defn- get-else [probe e a default]
  (when (nil? default)
    (invalid "get-else: nil default value is not supported" {}))
  (if-let [facts (seq (entity-facts probe e a))]
    (let [first-value (nth (first facts) 2)]
      ;; get-else reads the first EAV datom, including on cardinality-many attributes.
      (reduce (fn [best fact]
                (let [value (nth fact 2)]
                  (if (neg? (compare (stored-value-key value) (stored-value-key best))) value best)))
              first-value (rest facts)))
    default))

(defn- get-some-attribute [probe e & attrs]
  (some (fn [attr]
          (when (seq (entity-facts probe e attr))
            [attr (get-else probe e attr false)]))
        attrs))

(def ^:private operators
  {"="        [1 nil =]
   "+"        [0 nil +]
   "-"        [1 nil -]
   "*"        [0 nil *]
   "/"        [1 nil /]
   "not="     [1 nil not=]
   "!="       [1 nil not=]
   "=="       [1 nil clojure.core/==]
   "<"        [1 nil (ordered neg?)]
   "<="       [1 nil (ordered #(not (pos? %)))]
   ">"        [1 nil (ordered pos?)]
   ">="       [1 nil (ordered #(not (neg? %)))]
   "and"      [0 nil truth-and]
   "or"       [0 nil truth-or]
   "not"      [1 1 not]
   "in"       [2 3 in]
   "not-in"   [2 2 not-in]
   "like"     [2 3 like]
   "not-like" [2 3 not-like]
   "tuple" [0 nil vector]
   "ground" [1 1 identity]
   "get-some" [3 nil get-some-attribute :source]
   "get-some-else" [4 nil (fn [probe e default & attrs]
                             (or (apply get-some-attribute probe e attrs) [nil default])) :source]
   "missing?" [3 3 missing? :source]
   "get-else" [4 4 get-else :source]})

(defonce ^:private registered-functions (atom {}))

(defn register-function!
  "Expose a named local function to the embedded query evaluator."
  [sym f]
  (when-not (and (symbol? sym) (namespace sym) (ifn? f))
    (invalid "Expected a qualified query function and a callable implementation" {:symbol sym}))
  (swap! registered-functions assoc (str sym) [0 nil f])
  sym)

(declare compile-call)

(defn- compile-argument [arg]
  (cond
    (instance? datalevin.parser.Variable arg)
    (let [sym (:symbol arg)]
      {:vars #{sym} :run (fn [row _] (get row sym))})

    (instance? datalevin.parser.Constant arg)
    (let [value (:value arg)]
      (if (list? value)
        (compile-call (p/parse-plain-symbol (first value)) (mapv p/parse-fn-arg (rest value)))
        {:literal value :run (fn [_ _] value)}))

    :else (invalid "Unsupported Jolt query expression argument" {:form arg})))

(defn- prepare-invoke [op invoke args]
  (cond
    (and (#{"like" "not-like"} op) (contains? (second args) :literal)
         (or (= 2 (count args)) (contains? (nth args 2) :literal)))
    (let [matcher (compile-like (:literal (second args)) (:literal (get args 2)) compile-compound)]
      (if (= "not-like" op)
        (fn [text & _] (not (matcher text)))
        (fn [text & _] (matcher text))))

    (and (#{"in" "not-in"} op) (contains? (second args) :literal)
         (let [value (:literal (second args))] (and (coll? value) (not (map? value)))))
    (let [members (set (:literal (second args)))]
      (if (= "not-in" op)
        (fn [text _] (not (members text)))
        (fn [text _ & [negate?]] (if negate? (not (members text)) (members text)))))

    :else invoke))

(defn compile-call [f args]
  (let [op (when (instance? datalevin.parser.PlainSymbol f) (str (:symbol f)))
        [minimum maximum invoke source?] (or (get operators op) (get @registered-functions op))
        n (count args)]
    (when-not (and invoke (<= minimum n) (or (nil? maximum) (<= n maximum)))
      (invalid "Unsupported Jolt query predicate" {:form [f args]}))
    (when (and source?
               (not (and (instance? datalevin.parser.SrcVar (first args))
                         (= '$ (:symbol (first args))))))
      (invalid "Expected the default database source" {:form [f args]}))
    (let [compiled (mapv compile-argument (if source? (rest args) args))
          readers (mapv :run compiled)
          invoke (prepare-invoke op invoke compiled)]
      {:vars (into #{} (mapcat :vars) compiled)
       :run (fn [row probe]
              ;; JVM nested calls resolve every argument before invoking and/or.
              (let [values (mapv #(% row probe) readers)]
                (if source? (apply invoke probe values) (apply invoke values))))})))
