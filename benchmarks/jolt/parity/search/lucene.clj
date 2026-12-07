(ns search-lucene-control
  (:require [clojure.java.io :as io]
            [lucene.bench :as upstream])
  (:import [java.nio.file Paths]
           [org.apache.lucene.analysis.standard ClassicAnalyzer]
           [org.apache.lucene.index DirectoryReader]
           [org.apache.lucene.queryparser.classic QueryParser]
           [org.apache.lucene.search IndexSearcher]
           [org.apache.lucene.store FSDirectory]))

(defn capture! [path queries target]
  (with-open [dir (FSDirectory/open (Paths/get path (into-array String [])))
              reader (DirectoryReader/open dir)
              analyzer (ClassicAnalyzer.)
              r (io/reader queries)
              out (io/writer target)]
    (let [searcher (IndexSearcher. reader)]
      (doseq [text (line-seq r)]
        (let [query (.parse (QueryParser. "text" analyzer) text)
              docs (.search searcher query 10)
              urls (mapv #(.get (.doc searcher (.-doc %)) "url") (.-scoreDocs docs))]
          (.write out (pr-str urls))
          (.write out "\n")))
      (println "Reopened Lucene documents" (.numDocs reader)))))

(let [[phase & args] *command-line-args*]
  (case phase "index" (apply upstream/index-wiki-json args) "query" (apply capture! args)))
