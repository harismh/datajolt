(require '[clojure.java.io :as io]
         '[datalevin.core :as d]
         '[idoc-bench.core :as bench])

(defn original [name] (ns-resolve 'idoc-bench.core name))
(defn write-row! [out row] (.write out (str (pr-str row) "\n")))

(defn checks [docs]
  (mapv (fn [spec]
          {:spec spec :query ((original 'spec->idoc-query) spec)
           :expected (vec (sort ((original 'reference-query-ids) docs spec)))})
        ((original 'verification-specs) docs)))

(defn capture! [dir initial-docs opts actual-jvm?]
  (let [workload (:workload opts)
        name (name workload)
        seed (:seed opts)
        warmup ((original 'generate-schedule) opts (:warmup opts) (+ seed 1000003))
        operations ((original 'generate-schedule) opts (:ops opts) (+ seed 2000003))
        reference (atom initial-docs)
        handlers (when actual-jvm?
                   ((original 'datalevin-handlers)
                    (assoc opts :dir (str (io/file dir (str "jvm-db-" name))) :keep-db? true)
                    (atom initial-docs)))
        context (when handlers ((:make-thread handlers) :replay))]
    (try
      (when handlers ((:load! handlers)))
      (with-open [out (io/writer (io/file dir (str name ".ednl")))]
        (doseq [[phase schedule] [[:warmup warmup] [:measurement operations]]
                operation schedule]
          (let [{:keys [op id spec]} operation
                old (when id (nth @reference (dec id)))
                [doc patch] (case op
                              :update ((original 'update-doc-patch) old operation)
                              :rmw ((original 'rmw-doc-patch) old operation)
                              [nil nil])
                expected (case op
                           :read old
                           (:update :rmw) doc
                           :idoc (vec (sort ((original 'reference-query-ids) @reference spec))))]
            (when handlers
              (let [actual (case op
                             :read ((:op-read handlers) context operation)
                             :idoc (vec (sort ((:op-idoc handlers) context operation)))
                             (:update :rmw)
                             (do ((if (= op :update) (:op-update handlers) (:op-rmw handlers))
                                  context operation)
                                 ((:op-read handlers) context operation)))]
                (assert (= expected actual) (pr-str [name phase (:schedule-index operation) op]))))
            (when patch (swap! reference assoc (dec id) doc))
            (write-row! out {:phase phase :operation operation :expected expected
                             :patch patch
                             :query (when spec ((original 'spec->idoc-query) spec))}))))
      (let [digest (original 'schedule-digest)
            summary {:workload workload :records (:records opts) :seed seed
                     :warmup (:warmup opts) :ops (:ops opts) :idoc-ratio (:idoc-ratio opts)
                     :dataset-sha256 (digest initial-docs)
                     :warmup-sha256 (digest warmup) :measurement-sha256 (digest operations)
                     :warmup-counts (frequencies (map :op warmup))
                     :measurement-counts (frequencies (map :op operations))
                     :query-shapes (frequencies (keep #(get-in % [:spec :type]) (concat warmup operations)))
                     :checked-jvm-native-queries (boolean handlers)}]
        (spit (io/file dir (str name "-metadata.edn")) (pr-str summary))
        (spit (io/file dir (str name "-reopen.edn")) (pr-str (checks @reference)))
        (with-open [out (io/writer (io/file dir (str name "-final.ednl")))]
          (doseq [doc @reference] (write-row! out doc)))
        (prn summary))
      (finally
        (when handlers ((:close-thread handlers) context) ((:close! handlers)))))))

(let [[root records warmup operations workloads mode] *command-line-args*
      opts (assoc bench/default-opts :records (parse-long records) :warmup (parse-long warmup)
                  :ops (parse-long operations))
      docs ((original 'generate-docs) (:records opts) (:seed opts))]
  (.mkdirs (io/file root))
  (with-open [out (io/writer (io/file root "docs.ednl"))]
    (doseq [doc docs] (write-row! out doc)))
  (doseq [workload (clojure.string/split workloads #",")]
    (capture! root docs (assoc opts :workload (keyword workload)
                               :durability-profile (if (= "relaxed-jvm" mode) :relaxed :strict))
              (#{"strict-jvm" "relaxed-jvm"} mode))))
(shutdown-agents)
