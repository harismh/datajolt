(ns prepare-ordered-min
  (:require [clojure.edn :as edn]
            [datalevin.core :as d]
            [datalevin.jolt.columns :as columns]
            [datalevin.jolt.transactional-columns :as transactional]))

(defn prepare! [path]
  (let [snapshot (ns-resolve 'datalevin.core 'with-snapshot-txn)
        snapshot-id (ns-resolve 'datalevin.core 'transactional-column-snapshot-id)]
    (with-open [conn (d/get-conn path)]
      (d/with-db conn
        (fn [db]
          (snapshot db
            (fn [txn header]
              (let [{:keys [groups revision]} (:transactional-base header)]
                (assert (and groups (= revision (:revision header)))
                        "Ordered minimum preparation needs an immutable typed column base")
                (transactional/with-columns txn groups (snapshot-id db groups)
                  (fn [handle]
                    (let [start (System/nanoTime)
                          report (columns/execute handle "PREPARE-ORDERED-MIN\n")]
                      (when (.startsWith ^String report "!")
                        (throw (ex-info (subs report 1) {})))
                      (prn (assoc (edn/read-string report) :revision revision
                                   :elapsed-ms (/ (- (System/nanoTime) start) 1e6)))
                      (println "ORDERED-MINIMUM-INDEXES-PREPARED"))))))))))))

(when-let [path (first *command-line-args*)]
  (prepare! path))
