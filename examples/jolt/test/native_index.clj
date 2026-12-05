(ns native-index
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]
            [datalevin.jolt.lmdb :as lmdb]))

(def header-key "datalevin/jolt/header")
(def schema {:idx/number {:db/valueType :db.type/long}
             :idx/text {:db/valueType :db.type/string :db/cardinality :db.cardinality/many}
             :idx/keyword {:db/valueType :db.type/keyword :db/cardinality :db.cardinality/many}
             :idx/flag {:db/valueType :db.type/boolean :db/cardinality :db.cardinality/many}
             :idx/ref {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}})
(def size 512)

(defn verify! [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Native index fixture mismatch" {:expected expected :actual actual}))))

(defn raw-store [path write? f]
  (let [env (lmdb/open path)]
    (try (lmdb/transact env write? f)
         (finally (lmdb/close-env env)))))

(defn seed-v1! [path]
  (raw-store path true
    (fn [txn]
      (lmdb/store! txn header-key
                   (pr-str {:datalevin.jolt/format 1 :schema schema :revision 5 :high-id size}))
      (doseq [e (range 1 (inc size))]
        (lmdb/store! txn (str "e/" e) (pr-str {:idx/number #{(- e 256)}}))))))

(defn indexes-in [path]
  (raw-store path false
    (fn [txn]
      [(edn/read-string (lmdb/lookup txn header-key))
       (lmdb/reduce-entries txn "a/" "a/~" (fn [n _ _] (inc n)) 0)])))

(defn migrate! [path]
  (seed-v1! path)
  (let [store! lmdb/store!
        writes (atom 0)]
    (verify! "injected migration failure"
             (try
               (with-redefs [lmdb/store! (fn [txn key value]
                                           (when (and (.startsWith key "a/") (= 2 (swap! writes inc)))
                                             (throw (ex-info "injected migration failure" {})))
                                           (store! txn key value))]
                 (with-open [conn (d/get-conn path)] :unexpected))
               (catch Exception ex (ex-message ex)))))
  (let [[header n] (indexes-in path)]
    (verify! [1 5 size 0] [(:datalevin.jolt/format header) (:revision header) (:high-id header) n]))
  (with-open [conn (d/get-conn path)]
    (verify! 5 (:revision @conn)))
  (let [[header n] (indexes-in path)]
    (verify! [2 5 size size] [(:datalevin.jolt/format header) (:revision header) (:high-id header) n])))

(defn cursor-observation [f]
  (let [cursor-get lmdb/cursor-get
        trace (atom [])
        result (with-redefs [lmdb/cursor-get (fn [cursor key value op]
                                               (let [rc (cursor-get cursor key value op)]
                                                 (swap! trace conj [op rc])
                                                 rc))]
                 (f))]
    [result @trace]))

(defn numbers [database first-value last-value]
  (mapv (juxt :e :v) (d/index-range database :idx/number first-value last-value)))

(defn bounded-scans! [path]
  (with-open [conn (d/get-conn path)]
    (let [old @conn
          [point point-trace] (cursor-observation #(d/datoms old :ave :idx/number 12))
          [span span-trace] (cursor-observation #(numbers old 11 13))]
      (verify! [{:e 268 :a :idx/number :v 12}] point)
      (verify! [[268 12]] (numbers old 12 12))
      (verify! [[267 11] [268 12] [269 13]] span)
      (verify! [[17 0] [8 0]] point-trace)
      (verify! [[17 0] [8 0] [8 0] [8 0]] span-trace)
      (prn {:migrated-entries size :point-cursor-entries (count point-trace)
            :range-cursor-entries (count span-trace)})
      (let [report (d/transact! conn [[:db/add 900 :idx/number 12]
                                      [:db/add 901 :idx/number Long/MIN_VALUE]
                                      [:db/add 902 :idx/number Long/MAX_VALUE]
                                      [:db/retract 267 :idx/number 11]])
            after (:db-after report)]
        (verify! [[[267 11] [268 12] [269 13]] []]
                 (cursor-observation #(numbers old 11 13)))
        (verify! [[268 12] [900 12] [269 13]] (numbers after 11 13))
        (verify! [[{:e 900 :a :idx/number :v 12}] [[17 0] [8 0]]]
                 (cursor-observation #(d/datoms after :ave :idx/number 12 900)))
        (verify! [[901 Long/MIN_VALUE]] (numbers after nil Long/MIN_VALUE))
        (verify! [[902 Long/MAX_VALUE]] (numbers after Long/MAX_VALUE nil))
        (verify! [] (numbers after 22 21)))))
  (let [closed (with-open [conn (d/get-conn path)] @conn)]
    (verify! [[[268 12] [900 12] [269 13]] []]
             (cursor-observation #(numbers closed 11 13)))))

(defn typed-values! [path]
  (let [long-text (apply str (repeat 2000 "🧪"))
        text-order ["" "A" "a" "a\u0000" "aa" "ab" "ä" "\ue000" "𐀀" "😀" "😀a" "🧪"]
        keyword-order [:a :x :z :a/a :a/q :zz/k :zz/ :zz/🧪]
        verify-order! (fn [database]
                        (verify! text-order (mapv :v (d/index-range database :idx/text "" "🧪")))
                        (verify! ["\ue000" "𐀀" "😀" "😀a"] (mapv :v (d/index-range database :idx/text "\ue000" "😀a")))
                        (verify! keyword-order (mapv :v (d/index-range database :idx/keyword nil nil)))
                        (verify! [:zz/ :zz/🧪] (mapv :v (d/index-range database :idx/keyword :zz/ :zz/🧪))))
        values {:idx/text text-order :idx/keyword keyword-order :idx/flag [false true]
                :idx/ref [1 42 Long/MAX_VALUE]}]
    (with-open [conn (d/create-conn path schema)]
      (d/transact! conn (vec (for [[a vs] values v (reverse vs)] [:db/add 99 a v])))
      (let [database @conn]
        (verify-order! database)
        (doseq [[a vs] values]
          (verify! vs (mapv :v (d/index-range database a nil nil)))
          (verify! vs (mapv :v (d/datoms database :ave a))))
        (verify! (mapv :a (d/datoms database :ave))
                 (mapcat (fn [a] (repeat (count (get values a)) a)) (sort (keys values))))
        (d/transact! conn [[:db/add 100 :idx/text long-text]])
        (verify-order! database)))
    (with-open [conn (d/get-conn path)]
      (let [db @conn
            [long-point trace] (cursor-observation #(d/datoms db :ave :idx/text long-text))]
        (verify-order! db)
        (verify! [{:e 100 :a :idx/text :v long-text}] long-point)
        ;; Cold overflow fallback builds the immutable entity map on first use.
        ;; Two entity records and the terminal MDB_NOTFOUND exhaust this cursor.
        (verify! [[17 0] [8 0] [8 -30798]] trace)
        (verify! [long-point []] (cursor-observation #(d/datoms db :ave :idx/text long-text)))
        (verify! [long-text] (mapv :v (d/index-range db :idx/text long-text long-text))))
      (d/transact! conn [[:db/retract 100 :idx/text long-text]])
      (let [[point trace] (cursor-observation #(d/datoms @conn :ave :idx/text "😀"))]
        ;; @conn uses a cached snapshot here, so only the native index cursor is observed.
        (verify! [{:e 99 :a :idx/text :v "😀"}] point)
        (verify! [[17 0] [8 0]] trace)))))

(let [[migration-dir types-dir] *command-line-args*]
  (migrate! migration-dir)
  (bounded-scans! migration-dir)
  (typed-values! types-dir)
  (prn {:migration-rollback :passed :reopen :passed :ordered-types :passed :overflow :passed}))
