(ns jolt-replay
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [datalevin.core :as d]
            [datalevin.jolt.columns :as bulk]))

(def ^:private phases [:warm :retained-1 :retained-2])

(defn- check! [condition message info]
  (when-not condition (throw (ex-info message info))))

(defn- append-record! [path record]
  (binding [*print-length* nil *print-level* nil]
    (spit path (str (pr-str record) "\n") :append true)))

(defn capture! [snapshot queries-file oracle-file output]
  (let [queries (edn/read-string (slurp queries-file))
        oracle (edn/read-string (slurp oracle-file))
        ids (set (map first queries))
        catalog (first (str/split-lines (slurp (io/file snapshot "catalog.tsv"))))
        required #{"DTLV-JOLT-BULK-LE64-V1\t277878454"
                   "DTLV-JOLT-BULK-MIXED-LE-V2\t277878454"}]
    (check! (contains? required catalog) "Expected the full immutable IMDb snapshot" {:catalog catalog})
    (check! (and (= 113 (count queries) (count ids) (count oracle))
                 (= ids (set (keys oracle))))
            "Expected the 113 original JOB queries and matching oracle rows" {})
    (check! (not (.exists (io/file output))) "Output already exists" {:path output})
    (with-open [db (bulk/open-db snapshot)]
      (append-record! output {:format :jolt/job-capture-v1 :facts 277878454 :queries 113 :phases phases})
      (doseq [phase phases]
        (prn {:jolt-pass-start phase})
        (doseq [[id q] queries]
          (let [started (System/nanoTime)
                rows (d/q q db)
                elapsed (- (System/nanoTime) started)
                expected (get oracle id)]
            (append-record! output {:phase phase :query id :elapsed-ns elapsed :rows rows})
            (check! (= expected rows) "Immutable Jolt JOB rows differ from the frozen oracle"
                    {:phase phase :query id :expected expected :actual rows})))
        (prn {:jolt-pass-checked phase :queries 113})))
    (prn {:jolt-timing-window-finished true :checked 339 :path output})))

(defn verify-capture! [queries-file oracle-file captured]
  (let [queries (edn/read-string (slurp queries-file))
        oracle (edn/read-string (slurp oracle-file))
        [header & records] (mapv edn/read-string (str/split-lines (slurp captured)))
        schedule (vec (for [phase phases [id _] queries] [phase id]))]
    (check! (= header {:format :jolt/job-capture-v1 :facts 277878454 :queries 113 :phases phases})
            "Unexpected capture header" {:header header})
    (check! (= 339 (count records) (count schedule)) "Unexpected capture length" {:rows (count records)})
    (doseq [[[expected-phase expected-id] {:keys [phase query elapsed-ns rows]}] (map vector schedule records)]
      (check! (and (= [expected-phase expected-id] [phase query])
                   (contains? oracle query)
                   (integer? elapsed-ns) (not (neg? elapsed-ns))
                   (= (get oracle query) rows))
              "Invalid captured result" {:phase phase :query query :time elapsed-ns :actual rows}))
    (prn {:verified-capture (count records)})))

(when (seq *command-line-args*)
  (apply capture! *command-line-args*))
