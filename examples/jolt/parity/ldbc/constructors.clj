(ns ldbc-constructor-replay
  (:require [clojure.java.io :as io]
            [ldbc-snb-bench.loader :as loader]
            [ldbc-snb-bench.schema :as schema])
  (:import [java.io BufferedOutputStream DataOutputStream]
           [java.util Date]))

(def constructors
  [[:place loader/load-places] [:organization loader/load-organizations]
   [:tagclass loader/load-tagclasses] [:tag loader/load-tags]
   [:person loader/load-persons] [:interest loader/load-person-interests]
   [:knows loader/load-person-knows] [:study loader/load-person-study-at]
   [:work loader/load-person-work-at] [:forum loader/load-forums]
   [:forum-tag loader/load-forum-tags] [:forum-member loader/load-forum-members]
   [:post loader/load-posts] [:post-tag loader/load-post-tags]
   [:comment loader/load-comments] [:comment-tag loader/load-comment-tags]
   [:likes-post loader/load-likes-post] [:likes-comment loader/load-likes-comment]])

(defn write-fact! [^DataOutputStream out attr-ids {:keys [e a v]}]
  (.writeLong out e)
  (.writeByte out (attr-ids a))
  (case (get-in schema/schema [a :db/valueType])
    :db.type/instant (.writeLong out (.getTime ^Date v))
    (:db.type/long :db.type/ref) (.writeLong out v)
    :db.type/string (let [bytes (.getBytes ^String v "UTF-8")]
                      (.writeInt out (alength bytes))
                      (.write out bytes 0 (alength bytes)))))

(defn capture! [dataset target per-table]
  (let [attr-ids (zipmap (sort (keys schema/schema)) (range))
        limit (when-not (= per-table "all") (parse-long per-table))]
    (when-not (or (= per-table "all") (pos-int? limit))
      (throw (ex-info "Pass a positive per-table Datom limit or all" {:value per-table})))
    (with-open [out (DataOutputStream. (BufferedOutputStream. (io/output-stream target) 1048576))]
      (doseq [[table load-table] constructors]
        (let [datoms (load-table dataset)
              n (reduce (fn [n datom] (write-fact! out attr-ids datom) (inc n))
                        0 (if limit (take limit datoms) datoms))]
          (prn :ldbc-datoms table n)
          (flush))))))

(when (seq *command-line-args*) (apply capture! *command-line-args*))
