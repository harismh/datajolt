(require '[clojure.edn :as edn]
         '[datalevin.core :as d]
         '[datalevin.jolt.posting-join :as posting]
         '[datalevin.jolt.sparse :as sparse])

(def owners [4398056519945 35184382097442 13194149534437 10007593
             21990242564616 10007100 15393172789959 4398056519825])

(defn profile-bridge [db-path out]
  (let [snapshot-reader (ns-resolve 'datalevin.core 'with-snapshot-txn)
        posting-var (ns-resolve 'datalevin.jolt.posting-join 'read-posting)
        original-posting @posting-var
        original-entity sparse/read-entity]
    (with-open [conn (d/get-conn db-path)]
      (d/with-db conn
        (fn [db]
          (assert (= 18 (:revision db)))
          (assert (= 55076359 (d/count-datoms db nil nil nil)))
          (snapshot-reader db
            (fn [txn _]
              (let [bridge (posting/bridge-reader txn (:schema db))
                    measured
                    (mapv
                      (fn [owner]
                        (let [t-post (volatile! 0), n-post (volatile! 0)
                              t-decode (volatile! 0), n-decode (volatile! 0)
                              start (System/nanoTime)
                              rows
                              (with-redefs-fn
                                {posting-var
                                 (fn [& args]
                                   (let [before (System/nanoTime) found (apply original-posting args)]
                                     (vswap! t-post + (- (System/nanoTime) before))
                                     (vswap! n-post + (count found))
                                     found))
                                 #'sparse/read-entity
                                 (fn [& args]
                                   (let [before (System/nanoTime) entity (apply original-entity args)]
                                     (vswap! t-decode + (- (System/nanoTime) before))
                                     (vswap! n-decode inc)
                                     entity))}
                                (fn []
                                  (vec (bridge :hasMember/person :hasMember/forum
                                               :message/hasCreator :message/isContainedIn owner))))
                              receipt {:owner owner :rows (count rows) :postings @n-post
                                       :entity-decodes @n-decode :posting-ms (/ @t-post 1e6)
                                       :entity-ms (/ @t-decode 1e6)
                                       :total-ms (/ (- (System/nanoTime) start) 1e6)}]
                          (prn receipt) (flush) receipt))
                      owners)]
                (spit out (str (pr-str measured) "\n"))
                (println "SF1-BRIDGE-PROFILE-OK" (count measured))))))))))

(when-let [[store out] (seq *command-line-args*)]
  (profile-bridge store out))
