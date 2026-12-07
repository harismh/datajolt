(require '[datalevin.core :as d]
         '[datalevin.jolt.lmdb :as lmdb]
         '[datalevin.jolt.posting-join :as posting]
         '[datalevin.jolt.sparse :as sparse])

(def ref-type {:db/valueType :db.type/ref})
(def groups (assoc ref-type :db/cardinality :db.cardinality/many))
(def schema
  {:left/owner ref-type :left/group groups :left/live {:db/valueType :db.type/boolean}
   :right/owner ref-type :right/group groups :other/text {:db/valueType :db.type/string}})

(def joined
  '[:find ?group (count ?right) (count-distinct ?right)
    :with ?left
    :in $ ?owner
    :where
    [?left :left/owner ?owner] [?left :left/group ?group]
    [?right :right/owner ?owner] [?right :right/group ?group]
    [?left :left/live true]
    :order-by [1 :desc 0 :asc]])

(def large-id 1000000000000000000N)
(defn dataset []
  (concat [[1 :left/owner 50] [1 :left/group 1000] [1 :left/group 1001] [1 :left/live true]
           [2 :left/owner 50] [2 :left/group 1000] [2 :left/live true]
           [3 :left/owner 50] [3 :left/group 1000]
           [4 :right/owner 50] [4 :right/group 1000] [4 :right/group 1001]
           [5 :right/owner 50] [5 :right/group 1000]
           [6 :right/owner 50] [6 :right/group 1001]
           [7 :right/owner 50] [7 :right/group 1002]
           [8 :right/owner 50] [8 :right/group 1002]
           [large-id :other/text "Escaped \"quoted\" :left/group #{8032}"]
           [large-id :left/owner 50] [large-id :left/group 1002] [large-id :left/live true]
           [2100 :left/group 1002] [2100 :left/live true]
           [9100 :right/owner 777] [9100 :right/group 1002]]
          (map (fn [eid] [eid :left/owner 777]) (range 2000 10200))))

(defn verify-bridge [db owner expected path]
  (let [make-reader posting/bridge-reader
        observed (volatile! #{})
        actual (with-redefs [posting/bridge-reader
                             (fn [txn schema]
                               (let [reader (make-reader txn schema)]
                                 (fn [& args]
                                   (let [rows (apply reader args)]
                                     (vswap! observed conj (if (some? rows) :bridge :fallback))
                                     rows))))]
                 (d/q joined db owner))
        ordinary (with-redefs [posting/bridge-reader (constantly nil)] (d/q joined db owner))]
    (assert (= expected ordinary actual) (pr-str [owner expected ordinary actual]))
    (assert (= path @observed) (pr-str [owner path @observed]))))

(defn verify-native-reads [db]
  ((ns-resolve 'datalevin.core 'with-snapshot-txn)
   db
   (fn [txn _]
     (let [keys ["e/1" (str "e/" large-id) "e/2" "missing" "e/4" "e/1"]
           expected (mapv #(lmdb/lookup txn %) keys)
           actual (lmdb/with-text-lookup txn (fn [lookup] (mapv lookup keys)))
           lower (sparse/av-bound txn (:schema db) :left/owner 50)
           ids (mapv first (sparse/visit-ave txn lower))
           projected (sparse/reduce-ave-entities txn lower conj [])]
       (assert (= expected actual))
       (assert (and (nil? (nth actual 3)) (some? (second actual))))
       (assert (= ids projected))
       (assert (= (mapv type ids) (mapv type projected)))))))

(let [[dir] *command-line-args*
      initial (d/empty-db dir schema)
      expected [[1000 4 2] [1001 2 2] [1002 2 2]]]
  (binding [d/*sparse-fill* true]
    (d/fill-db initial (map #(apply d/datom %) (dataset))))
  (d/close-db initial)
  (with-open [conn (d/get-conn dir)
              peer (d/get-conn dir)]
    (let [old (d/db conn)]
      (d/with-db conn
        (fn [pinned]
          (verify-native-reads pinned)
          (verify-bridge pinned 50 expected #{:bridge})
          (verify-bridge pinned 777 [[1002 1 1]] #{:fallback})
          (d/transact! peer [[:db/retract 2 :left/live true]])
          (verify-bridge pinned 50 expected #{:bridge})))
      (d/transact! conn [[:db/retract 8 :right/group 1002]])
      (verify-bridge old 50 expected #{})
      (verify-bridge (d/db conn) 50 [[1000 2 2] [1001 2 2] [1002 1 1]] #{:bridge})))
  (println "SPARSE-BRIDGE-READS-VERIFIED"))
