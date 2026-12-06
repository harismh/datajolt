(ns idoc-parity.jolt
  (:require [datalevin.core :as d]))

(def doc (clojure.edn/read-string (slurp (System/getenv "IDOC_PARITY_FIXTURE"))))
(defn attempt [f]
  (try {:status :accepted :value (f)}
       (catch Exception e {:status :error :class (.getName (class e))
                           :message (ex-message e)})))

(let [[dir] *command-line-args*
      idoc-result (attempt #(d/create-conn dir
                                           {:mem/doc {:db/valueType :db.type/idoc
                                                      :db/domain "idoc-parity"}}))
      string-dir (str dir "-string")
      string-result
      (attempt #(with-open [conn (d/create-conn string-dir
                                                {:mem/doc {:db/valueType :db.type/string}})]
                  (d/transact! conn [{:db/id 1 :mem/doc doc}])))]
  ;; A plain EDN document can be serialized as data without being an indexed
  ;; Datalevin IDoc value. This round trip is deliberately separate from storage.
  (assert (= doc (clojure.edn/read-string (pr-str doc))))
  (prn {:edn-roundtrip :passed
        :idoc-schema idoc-result
        :map-under-string-schema string-result})
  (assert (= "Unsupported attribute schema" (:message idoc-result)))
  (assert (= "Unknown attribute or invalid value" (:message string-result)))
  (shutdown-agents))
