(ns datalevin-search-replay
  (:require [clojure.java.io :as io]
            [datalevin.core :as d]
            #?(:jolt [clojure.data.json :as json] :clj [datalevin.bench :as upstream]))
  (:import [java.io PushbackReader]
           [java.util.concurrent Callable Executors TimeUnit]))

(defn index! [directory wiki]
  #?(:jolt
     (with-open [db (d/open-kv directory {:mapsize 100000})
                 r (PushbackReader. (io/reader wiki))]
       (let [w (d/search-index-writer db)]
         (loop []
           (let [doc (json/read r :eof-error? false :eof-value ::end)]
             (when-not (= doc ::end)
               (d/write w (get doc "url") (get doc "text"))
               (recur))))
         (d/commit w)))
     :clj (upstream/index-wiki-json directory wiki)))

(defn queries! [directory queries output threads]
  (with-open [r (io/reader queries)
              out (io/writer output)]
    (let [db (d/open-kv directory)]
      (try
        (let [e (d/new-search-engine db)
              n (Long/parseLong threads)
              pool (if (zero? n) (Executors/newWorkStealingPool) (Executors/newFixedThreadPool (int n)))]
          (try
            (binding [*print-length* nil *print-level* nil]
              (doseq [batch (partition-all 128 (line-seq r))]
                (let [jobs (mapv (fn [q] (.submit pool ^Callable (fn [] (vec (d/search e q))))) batch)]
                  (doseq [job jobs]
                    (.write out (pr-str (.get job)))
                    (.write out "\n")))))
            (println "Reopened documents" (d/doc-count e))
            (finally (.shutdownNow pool) (.awaitTermination pool 1 TimeUnit/MINUTES))))
        (finally (d/close-kv db))))))

(when (seq *command-line-args*)
  (let [[op & args] *command-line-args*]
    (case op "index" (apply index! args) "query" (apply queries! args)))
  (shutdown-agents))
