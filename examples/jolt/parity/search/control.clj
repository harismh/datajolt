(ns standalone-search-control
  (:require [datalevin.core :as d]))

(defmacro with-kv [[db path opts] & body]
  `(let [~db (d/open-kv ~path ~opts)]
     (try ~@body (finally (d/close-kv ~db)))))

(defn seed [path]
  (with-kv [db path {:mapsize 1}]
    (let [w (d/search-index-writer db)
          bulk (d/search-index-writer db {:domain "corpus"})]
      (doseq [[ref text] [["a" "The quick fox"] ["b" "violet fox fox"] ["c" "the of and"] ["blank" ""]]]
        (d/write w ref text))
      (d/commit w)
      (doseq [i (range 600)] (d/write bulk (str "ref" i) (str "needle row" i)))
      (d/commit bulk))))

(defn reopened [path target]
  (with-kv [db path {}]
    (let [e (d/new-search-engine db)
          second (d/new-search-engine db {:domain "corpus"})
          results [(d/doc-count e) (d/doc-count second) (d/doc-indexed? e "a")
                   (mapv #(vec (d/search e %)) ["fox" "violet fox" "'quick fox'" "the" "missing"])
                   (vec (d/search e "fox" {:display :refs+scores}))
                   (vec (d/search e "fox" {:offset 1 :top 1}))
                   (vec (d/search second "row430")) (vec (d/search second "row599"))]]
      (assert (= [3 600 1] (subvec results 0 3)))
      (assert (= [["b" "a"] ["b" "a"] ["a" "b"] [] []] (nth results 3)))
      (assert (= [["a"] ["ref430"] ["ref599"]] (subvec results 5)))
      (spit target (pr-str results)))))

(when (seq *command-line-args*)
  (let [[phase & args] *command-line-args*]
    (case phase "seed" (apply seed args) "reopen" (apply reopened args)))
  (shutdown-agents))
