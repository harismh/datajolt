(ns remote-ycsb-case
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            #?@(:jolt [] :clj [[datalevin.util :as util]])
            [ycsb-bench.runner :as runner]
            [ycsb-bench.store :as store]))

(binding [*command-line-args* nil]
  (load-file (str (io/file (.getParentFile (io/file *file*))
                           #?(:jolt "embedded/native.jolt" :clj "reference.clj")))))

(defn capture! [path revision api workload workers records warmup operations]
  (assert (re-matches #"[0-9a-f]{40}" revision))
  (let [options (runner/options {:system :datalevin :mode :remote :api api :workload workload
                                 :client-counts [workers] :records records :warmup warmup
                                 :ops operations :seed 17 :durability :strict :keep-db? true})
        [config :as cases] (runner/cases options)]
    (assert (= 1 (count cases)))
    (let [result (runner/run-case! config)]
      (assert (= [warmup operations] (mapv #(get-in result [% :operations]) [:warmup :measured])))
      (assert (= :passed (get-in result [:validation :status]) (get-in result [:warmup :validation :status])))
      (spit path (pr-str (assoc result #?(:jolt :datalevin-jolt-commit :clj :datalevin-jvm-commit) revision)))
      (println "YCSB-REMOTE-CLOSED" api workload workers))))

(defn- audited-digest [directory config snapshot]
  (let [name (get-in snapshot [:storage :database-name])
        records (get-in snapshot [:validation :records])
        path (io/file directory "server" #?(:jolt name :clj (util/hexify-string name)))]
    (assert (and (pos-int? records) (.isFile (io/file path "data.mdb"))))
    (let [db (#'store/open-store! (:api config) (str path) (assoc config :mode :embedded :pool-size 1))]
      (try
        (assert (= records (store/record-count db)))
        (#?(:jolt native-ycsb/final-digest :clj ycsb-parity-reference/final-digest) db records)
        (finally (store/close-store! db))))))

(defn reopen! [capture output]
  (let [result (edn/read-string (slurp capture))
        config (:configuration result)
        directory (:database-directory result)
        warmup (:warmup result)]
    (assert (= ["ycsb-1" "ycsb-2"] (mapv #(get-in % [:storage :database-name]) [warmup result])))
    (let [audited (-> result
                      (assoc-in [:warmup :final-sha256] (audited-digest directory config warmup))
                      (assoc :final-sha256 (audited-digest directory config result)))]
      (spit output (pr-str audited))
      (println "YCSB-REMOTE-REOPENED" (:api config) (:workload config) (:threads config)))))

(when (seq *command-line-args*)
  (let [[mode & args] *command-line-args*]
    (try
      (case mode
        "run" (let [[output revision api workload workers records warmup operations] args]
                (capture! output revision (keyword api) (keyword workload) (parse-long workers)
                          (parse-long records) (parse-long warmup) (parse-long operations)))
        "reopen" (apply reopen! args))
      (finally (shutdown-agents)))))
