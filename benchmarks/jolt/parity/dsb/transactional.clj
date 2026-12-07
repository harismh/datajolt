(ns jolt.dsb-transactional
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [datalevin.core :as d]))

(binding [*command-line-args* nil] (load-file "parity/dsb/replay.clj"))

(defn read-edn [path] (edn/read-string (slurp path)))

(defn tables [canonical]
  (with-open [in (io/reader (io/file canonical "tables.ednl"))]
    (mapv edn/read-string (line-seq in))))

(defn seed [canonical path]
  (let [input (tables canonical)
        manifest (str (io/file canonical "schema.tsv"))
        schema (read-edn (io/file canonical "schema.edn"))
        initial (d/empty-db path schema {:closed-schema? true :kv-opts {:mapsize 32768}})]
    (try
      (let [[after total]
            (binding [d/*transactional-column-fill* true]
              (reduce (fn [[db total] {:keys [table datoms]}]
                        (let [start (System/nanoTime)
                              stream (d/canonical-datoms (str (io/file canonical (str table ".bin"))) manifest datoms)
                              next (d/fill-db db stream)
                              total (+ total datoms)]
                          (assert (= total (d/count-datoms next nil nil nil)))
                          (prn {:table table :datoms datoms :total total :revision (:revision next)
                                :milliseconds (/ (- (System/nanoTime) start) 1e6)})
                          (flush)
                          [next total]))
                      [initial 0] input))]
        (assert (= 24 (count input) (:revision after)))
        (assert (= :done (d/analyze after)))
        (println "DSB-TRANSACTIONAL-ADMITTED" total))
      (finally (d/close-db initial)))))

(defn verify [canonical manifest path output]
  (let [expected (reduce + (map :datoms (tables canonical)))
        {:keys [cases]} (read-edn manifest)
        conn (d/get-conn path)]
    (assert (= 480 (count cases)))
    (try
      (with-redefs-fn
        {(ns-resolve 'datalevin.core 'read-entities)
         (fn [& _] (throw (ex-info "Unexpected whole transactional store enumeration" {})))}
        (fn []
          (with-open [out (io/writer output)]
            (d/with-db conn
              (fn [db]
                (assert (= 24 (:revision db)))
                (assert (= expected (d/count-datoms db nil nil nil)))
                (let [matched (reduce (fn [n control]
                                        (let [before (System/nanoTime)
                                              row (jolt.dsb-replay/observe db control)
                                              observed (assoc row :milliseconds (/ (- (System/nanoTime) before) 1e6))]
                                          (.write out (str (pr-str observed) "\n"))
                                          (.flush out)
                                          (when-not (= :match (:status row)) (prn observed))
                                          (if (= :match (:status row)) (inc n) n)))
                                      0 cases)]
                  (assert (= 480 matched))
                  (println "DSB-TRANSACTIONAL-VERIFIED" matched)))))))
      (finally (d/close conn)))))

(def name-at '[:find ?name . :in $ ?e :where [?e :item/i_item_id ?name]])
(def first-item '[:find ?e . :where [?e :item/i_item_sk 1]])

(defn mutate [path]
  (let [conn (d/get-conn path)
        after-name "native-dsb-mutation-control"]
    (try
      (with-redefs-fn
        {(ns-resolve 'datalevin.core 'read-entities)
         (fn [& _] (throw (ex-info "Unexpected whole transactional store enumeration" {})))}
        (fn []
          (let [old (d/db conn)
                e (d/q first-item old)
                old-name (d/q name-at old e)
                prepared (d/prepare-q old name-at)]
            (assert (and (integer? e) (string? old-name)))
            (d/with-db conn
              (fn [pinned]
                (let [report (d/transact! conn [[:db/add e :item/i_item_id after-name]])
                      after (:db-after report)]
                  (assert (= 25 (:revision after)))
                  (assert (= old-name (d/q name-at pinned e) (d/q name-at old e)))
                  (assert (= after-name (d/q name-at after e) (d/execute-prepared prepared [e]))))))
            (d/close conn)
            (assert (= old-name (d/q name-at old e)))
            (let [reopened (d/get-conn path)]
              (try
                (assert (= after-name (d/q name-at (d/db reopened) e)))
                (finally (d/close reopened)))))))
      (println "DSB-TRANSACTIONAL-MUTATION-VERIFIED")
      (finally (when-not (d/closed? conn) (d/close conn))))))

(let [[phase & args] *command-line-args*]
  (apply (case phase "seed" seed "verify" verify "mutate" mutate) args))
