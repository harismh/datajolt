(ns native-like
  (:require [datalevin.core :as d]
            [datalevin.jolt.expressions]
            [datalevin.jolt.like :as native]))

(def ^:private compile-like
  (var-get (ns-resolve 'datalevin.jolt.expressions 'compile-like)))

(def ^:private compile-compound
  (var-get (ns-resolve 'datalevin.jolt.expressions 'compile-compound)))

(defn- baseline [pattern options]
  (compile-like pattern options nil))

(defn- prepared [pattern options]
  (compile-like pattern options compile-compound))

(defn- native-only [pattern options]
  (compile-like pattern options (fn [tokens _ _] (native/compile-ascii-compound tokens))))

(defn- verify! [label expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Native LIKE fixture mismatch"
                    {:label label :expected expected :actual actual}))))

(defn- result [f & args]
  (try [:value (apply f args)]
       (catch Exception e [:error (ex-message e)])))

(defn- words [alphabet maximum]
  (mapcat identity
          (take (inc maximum)
                (iterate (fn [level]
                           (for [prefix level suffix alphabet] (str prefix suffix)))
                         [""]))))

(defn differential! []
  (let [patterns (vec (words ["a" "b" "%" "_" "!%" "!_" "!!" "😀" "\n" "\u0000"] 3))
        texts (vec (words ["a" "b" "%" "_" "!" "é" "界" "😀" "\n" "\u0000"] 2))]
    (doseq [pattern patterns]
      (let [expected (baseline pattern nil)
            actual (prepared pattern nil)
            native (native-only pattern nil)]
        (doseq [text texts]
          (let [wanted (expected text)]
            (verify! [pattern text :prepared] wanted (actual text))
            (verify! [pattern text :native] wanted (native text))))))
    (doseq [[pattern options input]
            [["%a#%%b%" {:escape \#} "😀a%🔥b"]
             ["a%!!%b" nil "ax!😀b"]
             ["a%!_%b!" nil "ax_😀b"]
             ["%a__%b" nil "a😀\nb"]
             ["%😀%b" nil "a😀\nb"]
             ["a%!x%b" nil "axxb"]
             ["a%#x%b" {:escape \#} "axxb"]
             ["a%b" {:escape 42} "axb"]
             [nil nil "ab"]
             ["a%b" nil nil]
             ["a%b" nil 42]]]
      (verify! [pattern options input]
               (result #(let [f (baseline pattern options)] (f input)))
               (result #(let [f (prepared pattern options)] (f input)))))
    (verify! :anchor-overlap [false true true false]
             (mapv (prepared "aa%aa" nil) ["aaa" "aaaa" "aabcaa" "xaaaa"]))
    (verify! :ascii-compound true (some? (native/compile-ascii-compound [\a :many \b])))
    (verify! :code-point-wildcard true (some? (native/compile-ascii-compound [\a :one \b])))
    (verify! :non-ascii-pattern nil (native/compile-ascii-compound [\a :many \😀]))
    {:differential-checks (* 2 (count patterns) (count texts))}))

(def ^:private names
  [[1 "Downey, Robert"] [2 "A Robert Downey"] [3 "😀Downey\nRobert"]
   [4 "Downey 🌟 Robert"] [5 "Downey Roberts, no"] [6 "Dob%any🧪Robert"]
   [7 "Downey and Rob"] [8 "DowneyRobert"]])

(def ^:private compound
  '[:find ?e :where [?e :actor/name ?name] [(like ?name "%Downey%Robert%")]])
(def ^:private dynamic-compound
  '[:find ?e :in $ ?pattern :where [?e :actor/name ?name] [(like ?name ?pattern)]])
(def ^:private negative-compound
  '[:find ?e :where [?e :actor/name ?name] [(not-like ?name "%Downey%Robert%")]])

(defn reopened-query! [dir]
  (with-open [conn (d/create-conn dir {:actor/name {:db/valueType :db.type/string}})]
    (d/transact! conn (mapv (fn [[e name]] [:db/add e :actor/name name]) names)))
  (with-open [conn (d/get-conn dir)]
    (let [db (d/db conn)
          invocations (atom 0)
          compile-native native/compile-ascii-compound
          expected #{[1] [3] [4] [5] [8]}]
      (with-redefs [native/compile-ascii-compound
                    (fn [tokens]
                      (when-let [f (compile-native tokens)]
                        (fn [text] (swap! invocations inc) (f text))))]
        (verify! :static-query expected (d/q compound db))
        (verify! :dynamic-query expected (d/q dynamic-compound db "%Downey%Robert%"))
        (verify! :negated-query #{[2] [6] [7]} (d/q negative-compound db))
        (verify! :segment-matcher-no-encoding 0 @invocations)
        (verify! :static-underscore-query
                 #{[1] [4] [8]}
                 (d/q '[:find ?e :where [?e :actor/name ?name] [(like ?name "Downey%Rober_")]] db))
        (verify! :dynamic-underscore-query #{[1] [4] [8]}
                 (d/q dynamic-compound db "Downey%Rober_")))
      (verify! :native-calls (count names) @invocations)
      (verify! :escape-query #{[6]} (d/q dynamic-compound db "%Dob!%%Robert"))
      (verify! :unicode-wildcard-query #{[8]} (d/q dynamic-compound db "DowneyRober_"))
      (verify! :invalid-pattern
               [:error "Can only escape %, _, and the escape character in a LIKE pattern"]
               (result d/q dynamic-compound db "Downey%!x%Robert"))
      {:reopened-native-calls @invocations})))

(def ^:private timing-texts
  ["Downey, Robert" "Downey, Robert (I)" "Downey Johnson" "Downey, Jr 🌟 Robert"
   "A Robert Downey" "😀Downey\nRobert" "" "Robert" "No matching actor name"
   "Downey" "DowneyRoberRobert!" "Downey, Rober" "DowneyR" "DowneyRobert"])

(defn- trial [f rounds]
  (let [started (System/nanoTime)
        matches (loop [i 0 matches 0]
                  (if (= i rounds)
                    matches
                    (recur (inc i)
                           (reduce (fn [total text] (if (f text) (inc total) total))
                                   matches timing-texts))))]
    [(/ (- (System/nanoTime) started) 1000000.0) matches]))

(defn- timed-pattern [pattern]
  (let [matchers [(baseline pattern nil) (prepared pattern nil) (native-only pattern nil)]
        truth (mapv (first matchers) timing-texts)
        expected (* 500 (count (filter true? truth)))]
    (doseq [f matchers] (verify! :timing-sample truth (mapv f timing-texts)))
    (doseq [i [0 1 2 2 1 0]] (trial (nth matchers i) 500))
    (let [runs (mapv (fn [i] (let [[ms matches] (trial (nth matchers i) 500)]
                               (verify! :timed-results expected matches)
                               [i ms]))
                     [0 1 2 2 1 0 1 2 0 0 2 1 2 0 1])
          samples (fn [mode] (mapv second (filter #(= mode (first %)) runs)))
          median (fn [mode] (nth (sort (samples mode)) 2))]
      {:pattern pattern
       :evaluations-per-sample (* 500 (count timing-texts))
       :matches-per-sample expected
       :baseline-ms (samples 0) :prepared-ms (samples 1) :native-with-conversion-ms (samples 2)
       :baseline-median-ms (median 0) :prepared-median-ms (median 1)
       :native-with-conversion-median-ms (median 2)})))

(defn timing []
  (mapv timed-pattern ["%Downey%Robert%" "%Downey%Rober_%"]))

(when-let [dir (first *command-line-args*)]
  (prn (merge (differential!) (reopened-query! dir))))
