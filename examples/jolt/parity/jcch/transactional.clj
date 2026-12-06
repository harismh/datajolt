(ns jolt.jcch-transactional
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [datalevin.core :as d]))

(defn read-edn [path] (edn/read-string (slurp path)))

(defn tables [canonical]
  (with-open [in (io/reader (io/file canonical "tables.ednl"))]
    (mapv edn/read-string (line-seq in))))

(defn seed [canonical path]
  (let [input (tables canonical)
        manifest (str (io/file canonical "schema.tsv"))
        schema (read-edn (io/file canonical "schema.edn"))
        initial (d/empty-db path schema {:closed-schema? true :kv-opts {:mapsize 100000}})]
    (try
      (let [[after total]
            (binding [d/*transactional-column-fill* true]
              (reduce (fn [[db total] {:keys [table rows datoms]}]
                        (let [start (System/nanoTime)
                              stream (d/canonical-datoms (str (io/file canonical (str table ".bin"))) manifest datoms)
                              next (d/fill-db db stream)
                              total (+ total datoms)]
                          (assert (= total (d/count-datoms next nil nil nil)))
                          (prn {:table table :rows rows :datoms datoms :total total
                                :revision (:revision next)
                                :milliseconds (/ (- (System/nanoTime) start) 1e6)})
                          (flush)
                          [next total]))
                      [initial 0] input))]
        (assert (= 8 (count input) (:revision after)))
        (assert (= :done (d/analyze after)))
        (println "JCCH-TRANSACTIONAL-ADMITTED" total))
      (finally (d/close-db initial)))))

(defn capture [db {:keys [id mode query]}]
  (let [start (System/nanoTime)
        value (d/q query db)
        rows (if (coll? value) (mapv vec value) [[value]])]
    {:id id :mode mode :status :returned :rows rows
     :milliseconds (/ (- (System/nanoTime) start) 1e6)}))

(defn verify [canonical queries path output]
  (let [expected (reduce + (map :datoms (tables canonical)))
        cases (read-edn queries)
        conn (d/get-conn path)
        dest (io/file output)]
    (assert (= 44 (count cases)))
    (.mkdirs dest)
    (try
      (with-redefs-fn
        {(ns-resolve 'datalevin.core 'read-entities)
         (fn [& _] (throw (ex-info "Unexpected whole transactional store enumeration" {})))}
        (fn []
          (d/with-db conn
            (fn [db]
              (assert (= 8 (:revision db)))
              (assert (= expected (d/count-datoms db nil nil nil)))
              (assert (= 6000000 (d/count-datoms db nil :lineitem/order+linenumber nil)))
              (assert (= 800000 (d/count-datoms db nil :partsupp/part+supplier nil)))
              (doseq [{:keys [id mode] :as control} cases]
                (let [result (capture db control)]
                  (spit (io/file dest (str (name mode) "-q" id ".edn")) (pr-str result))))))))
      (println "JCCH-TRANSACTIONAL-CAPTURE-OK" (count cases))
      (finally (d/close conn)))))

(def primary [:lineitem/order+linenumber])
(def lookup-line '[:find ?line . :in $ ?e :where [?e :lineitem/linenumber ?line]])

(defn mutate [canonical path]
  (let [conn (d/get-conn path)
        e (inc (get-in (read-edn (io/file canonical "layout.edn")) ["lineitem" :base]))
        expected 99999]
    (try
      (with-redefs-fn
        {(ns-resolve 'datalevin.core 'read-entities)
         (fn [& _] (throw (ex-info "Unexpected whole transactional store enumeration" {})))}
        (fn []
          (let [old (d/db conn)
                old-line (d/q lookup-line old e)
                order (:lineitem/order (d/entity old e))
                key [order old-line]
                prepared (d/prepare-q old lookup-line)]
            (assert (= e (d/entid old [(first primary) key])))
            (d/with-db conn
              (fn [pinned]
                (let [report (d/transact! conn [[:db/add e :lineitem/linenumber expected]])
                      after (:db-after report)]
                  (assert (= 9 (:revision after)))
                  (assert (= old-line (d/q lookup-line pinned e) (d/q lookup-line old e)))
                  (assert (= expected (d/q lookup-line after e) (d/execute-prepared prepared [e])))
                  (assert (= e (d/entid after [(first primary) [order expected]])))
                  (assert (nil? (d/entid after [(first primary) key]))))))
            (d/close conn)
            (assert (= old-line (d/q lookup-line old e))))))
      (finally (when-not (d/closed? conn) (d/close conn))))
    (let [reopened (d/get-conn path)]
      (try
        (assert (= expected (d/q lookup-line (d/db reopened) e)))
        (finally (d/close reopened))))
    (println "JCCH-TRANSACTIONAL-MUTATION-VERIFIED")))

(let [[phase & args] *command-line-args*]
  (apply (case phase "seed" seed "verify" verify "mutate" mutate) args))
