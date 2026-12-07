(require '[datalevin.parser :as p]
         '[datalevin.query.aggregate :as agg])
(import '[datalevin.utl ArrayUtil]
        '[java.util Collections ArrayList Random])

(defn example-keys [n]
  (mapv (fn [i] [(+ 4398046511104 (* 31 i))
                (- -32985348833280 (* 2791 i))])
        (range n)))

(defn order-keys [keys mode seed]
  (case mode
    :forward keys
    :reverse (vec (reverse keys))
    :shuffled (let [items (ArrayList. keys)]
                (Collections/shuffle items (Random. seed))
                (vec items))))

(defn bucket16 [key]
  (let [hash (long (ArrayUtil/hashObjectArray (object-array key)))
        h (bit-and hash 0xffffffff)
        spread (bit-xor h (bit-shift-right h 20) (bit-shift-right h 12))]
    (bit-and 15 (bit-xor spread (bit-shift-right spread 7) (bit-shift-right spread 4)))))

(let [[path] *command-line-args*
      query '[:find ?a ?b (count-distinct ?v) :where [?a :fixture/key ?b] [?a :fixture/value ?v]]
      columns (p/find-elements (:qfind (p/parse-query query)))
      collision (some (fn [[_ keys]] (when (< 1 (count keys)) (subvec keys 0 2)))
                      (group-by bucket16 (example-keys 40)))
      inputs (cons collision (map example-keys [6 12 13 17 24 25 48 49 65]))
      tests
      (vec (for [keys inputs, mode [:forward :reverse :shuffled]
                 :let [keys (order-keys keys mode 42)
                       tuples (mapv #(conj % 1) keys)]]
             {:mode mode :tuples tuples :expected (vec (agg/aggregate columns {} tuples))}))]
  (assert (= (count (set (map bucket16 collision))) 1))
  (spit path (str (pr-str tests) "\n"))
  (println "PINNED-JVM-GROUP-ORDER-VERIFIED" (count tests)))
