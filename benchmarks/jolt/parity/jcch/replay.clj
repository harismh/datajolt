(ns jolt.jcch-replay
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [datalevin.core :as d]
            [datalevin.jolt.columns :as columns]))

(defn capture [db {:keys [id mode query]}]
  (try
    (let [value (d/q query db)
          rows (if (coll? value) (mapv vec value) [[value]])]
      {:id id :mode mode :status :returned :rows rows})
    (catch Exception failure
      {:id id :mode mode :status :error :message (ex-message failure)
       :form (some-> (:form (ex-data failure)) pr-str)})))

(let [[manifest store output & query-ids] *command-line-args*
      selected (set (map parse-long query-ids))
      cases (filterv #(or (empty? selected) (selected (:id %)))
                     (edn/read-string (slurp manifest)))
      dest (io/file output)]
  (assert (seq cases))
  (.mkdirs dest)
  (with-open [db (columns/open-db store)]
    (doseq [control cases]
      (let [{:keys [id mode status rows message] :as result} (capture db control)]
        (spit (io/file dest (str (name mode) "-q" id ".edn")) (pr-str result))
        (println "JCCH" (name mode) id (name status) (or message (count rows))))))
  (println "JCCH-CAPTURE-OK" (count cases)))
