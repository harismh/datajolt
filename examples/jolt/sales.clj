(ns sales
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]))

(def schema
  {:customers/name {:db/valueType :db.type/string}
   :sales/customer {:db/valueType :db.type/ref}
   :sales/year {:db/valueType :db.type/long}
   :sales/total {:db/valueType :db.type/long}})
(def sales-query
  '[:find ?sale ?name ?total :in $ ?year
    :where [?sale :sales/year ?year] [?sale :sales/total ?total]
           [?sale :sales/customer ?cid] [?cid :customers/name ?name]])

(defn verify! [expect actual]
  (when-not (= expect actual)
    (throw (ex-info "Fixture mismatch" {:expected expect :actual actual}))))

(defn seed! [dir]
  (with-open [conn (d/create-conn dir schema)]
    (verify! 0 (d/count-datoms @conn nil nil nil))
    (d/transact! conn (mapv (fn [i] [:db/add i :customers/name (str "Customer-" i)]) [1 2 3]))
    (doseq [batch (partition-all 6 (range 17))]
      (d/transact! conn
                   (vec (mapcat (fn [i]
                                  (let [eid (+ 4 i)]
                                    [[:db/add eid :sales/customer (inc (mod i 3))]
                                     [:db/add eid :sales/year (+ 2024 (mod i 4))]
                                     [:db/add eid :sales/total (+ 10 i)]]))
                                batch))))))

(defn check! [dir fixture]
  (with-open [conn (d/get-conn dir)]
    (let [db (d/db conn)
          rows (->> (d/q sales-query db 2026) (sort-by first) vec)]
      (verify! 54 (d/count-datoms db nil nil nil))
      (verify! (edn/read-string (slurp fixture)) rows)
      (verify! [] (d/q '[:find [?e ...] :where [?e :sales/year 1970]] db))
      (verify! 6 (d/q '[:find ?e . :where [?e :sales/total 12]] db))
      (verify! [[6 :sales/total 12]] (mapv (juxt :e :a :v) (d/datoms db :ave :sales/total 12)))
      (prn {:facts 54 :rows rows}))))

(let [[mode dir fixture] *command-line-args*]
  (case mode "seed" (seed! dir) "check" (check! dir fixture)))
