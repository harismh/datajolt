(ns datalevin-kv-parity
  (:refer-clojure :exclude [run!])
  (:require [datalevin.core :as d]))

(defn rejected? [f]
  (try (f) false (catch Throwable _ true)))

(defn seed! [db]
  (doseq [n ["records" "typed" "counter"]] (d/open-dbi db n))
  (d/transact-kv db "records"
    (mapv (fn [s] [:put s [s "payload"] #{:nooverwrite}]) ["" "b" "z" "é" "a"])
    :string :data)
  (let [rollback (rejected? #(d/transact-kv db "records"
                              [[:put "rolled-back" []] [:put "b" [] #{:nooverwrite}]] :string :data))]
    (assert rollback))
  (assert (= :transacted (d/update-kv db "records" "b" assoc :string :data 1 "updated")))
  (d/transact-kv db [[:put "typed" -7 {:name "Jo" :age 42} :long :data]
                     [:put "counter" "n" 0 :string :long]])
  (let [jobs (mapv (fn [_] (future (dotimes [_ 32] (d/update-kv db "counter" "n" inc :string :long))))
                   (range 4))]
    (doseq [job jobs] @job))
  (assert (rejected? #(d/update-kv db "counter" "n" (fn [_] (throw (ex-info "abort" {}))) :string :long)))
  (d/open-dbi db "scratch")
  (d/transact-kv db "scratch" [[:put "x" 1]] :string :long)
  (d/clear-dbi db "scratch")
  (assert (zero? (d/entries db "scratch")))
  (d/drop-dbi db "scratch"))

(defn read-state [db]
  (let [p (d/prepare-get-value db "records" :string :data)
        window #(vec (d/get-first-n db "records" 3 % :string :data))]
    [(vec (sort (d/list-dbis db)))
     (mapv #(d/entries db %) ["records" "typed" "counter"])
     (d/get-value db "typed" -7 :long :data false)
     (d/get-value db "counter" "n" :string :long)
     [(p "b") (d/execute-prepared p "é") (d/execute-prepared p db "a")]
     [(p "rolled-back") (rejected? #(d/get-value db "scratch" "x" :string :long))]
     (mapv window [[:all] [:all-back] [:at-least "a"] [:at-most-back "y"]
                   [:open "a" "é"] [:open-closed-back "é" "a"] [:closed "c" "c"]])
     (vec (d/get-range db "records" [:closed-open-back "z" "a"] :string :data))]))

(defn run! [phase dir output]
  (let [db (d/open-kv dir {:mapsize 1 :wal? false})]
    (try
      (when (= phase "seed") (seed! db))
      (let [rows (read-state db)]
        (assert (= [5 1 1] (nth rows 1)))
        (assert (= 128 (nth rows 3)))
        (assert (= [nil true] (nth rows 5)))
        (spit output (pr-str rows)))
      (finally (d/close-kv db))))
  (println "KV-PARITY" phase))

(when (seq *command-line-args*)
  (apply run! *command-line-args*)
  (shutdown-agents))
