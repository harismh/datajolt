(require '[access-path-bench.core] '[datalevin.core :as d]
         '[clojure.edn :as edn] '[clojure.java.io :as io])

(defn original [sym]
  (deref (ns-resolve 'access-path-bench.core sym)))

(let [[root] *command-line-args*
      rows (with-open [in (io/reader (str root "/jolt-results.ednl"))]
             (mapv edn/read-string (line-seq in)))
      conn (d/get-conn (str root "/jvm-db"))]
  (try
    (let [db (d/db conn)
          checks
          (mapv (fn [{:keys [name conventional adaptive jvm]}]
                  (let [query ((original 'query-with-limit) (:query jvm) -1)
                        expected (set ((original 'execute) false query (into [db] (:args jvm))))
                        all (concat (:rows conventional) (:rows adaptive) (:baseline jvm) (:adaptive jvm))]
                    {:name name
                     :unlimited-jvm-rows (count expected)
                     :member-checks (count all)
                     :all-members? (every? expected all)}))
                (filter #(#{:idoc :control} (:name %)) rows))]
      (assert (= 2 (count checks)))
      (assert (every? :all-members? checks))
      (spit (str root "/unlimited-windows.edn") (str (pr-str checks) "\n"))
      (prn checks))
    (finally (d/close conn))))
