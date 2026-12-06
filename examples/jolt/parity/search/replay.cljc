(ns datalevin-search-replay
  (:require [clojure.java.io :as io]
            [datalevin.core :as d]
            [datalevin.bench :as upstream])
  (:import [java.util.concurrent Executors TimeUnit]))

(defn index! [directory wiki]
  (upstream/index-wiki-json directory wiki))

(defn queries! [directory queries output threads]
  (let [texts (with-open [r (io/reader queries)] (vec (line-seq r)))
        expected (frequencies texts)
        indexes (zipmap (keys expected) (range))
        answers (object-array (count expected))
        completed (int-array (count expected))
        n (Long/parseLong threads)
        pool (if (zero? n) (Executors/newWorkStealingPool) (Executors/newFixedThreadPool (int n)))
        db (d/open-kv directory)
        search d/search]
    (try
      (let [engine (d/new-search-engine db)]
        (with-redefs [d/search
                      (fn [engine text]
                        (let [rows (vec (search engine text))
                              i (get indexes text)]
                          (locking answers
                            (when-let [previous (aget answers i)]
                              (assert (= previous rows) "A repeated query returned different results"))
                            (aset answers i rows)
                            (aset-int completed i (inc (aget completed i))))
                          rows))]
          (#'upstream/search n pool engine queries (count texts)))
        (doseq [[text amount] expected]
          (assert (= amount (aget completed (indexes text))) "Search did not complete every input"))
        (with-open [out (io/writer output)]
          (binding [*print-length* nil *print-level* nil]
            (doseq [text texts]
              (.write out (pr-str (aget answers (indexes text))))
              (.write out "\n"))))
        (println "Reopened documents" (d/doc-count engine)))
      (finally
        (.shutdownNow pool)
        (.awaitTermination pool 1 TimeUnit/MINUTES)
        (d/close-kv db)))))

(when (seq *command-line-args*)
  (let [[op & args] *command-line-args*]
    (case op "index" (apply index! args) "query" (apply queries! args)))
  (shutdown-agents))
