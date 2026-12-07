(ns index-order
  (:require [datalevin.core :as d]))

(defn observe [db]
  {:full (mapv :v (d/datoms db :ave :text))
   :bounded (mapv :v (d/index-range db :text "" "😀"))
   :keywords (mapv :v (d/index-range db :tag nil nil))})

(let [[dir] *command-line-args*
      strings ["A" "aa" "a" "ä" "" "𐀀" "😀" "🧪"]
      keywords [:z :a/q :a/a :zz/k :x :a]]
  (with-open [conn (d/create-conn dir {:text {:db/valueType :db.type/string}
                                       :tag {:db/valueType :db.type/keyword}
                                       :tick {:db/valueType :db.type/long}})]
    (d/transact! conn
      (vec (concat (map-indexed (fn [i v] [:db/add (inc i) :text v]) strings)
                   (map-indexed (fn [i v] [:db/add (inc i) :tag v]) keywords))))
    (let [old (d/db conn)
          current (observe old)]
      (d/transact! conn [[:db/add 99 :tick 1]])
      ;; A different revision forces Jolt's old view onto the memory path.
      (println "PARITY-RESULT" (pr-str [current (observe old) (observe (d/db conn))])))))
