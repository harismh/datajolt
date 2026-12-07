(require '[clojure.edn :as edn]
         '[clojure.string :as str])

(let [[src dst] *command-line-args*
      [attrs schema] (edn/read-string (slurp src))
      types {:db.type/string "s" :db.type/ref "r" :db.type/long "l"}
      column (fn [attr]
               (let [{:db/keys [valueType cardinality]} (schema attr)
                     tag (types valueType)]
                 (when-not (and tag (or (nil? cardinality) (= cardinality :db.cardinality/one)))
                   (throw (ex-info "Bulk columns require cardinality-one strings, refs or longs"
                                   {:attr attr})))
                 (str attr "\t" tag)))]
  (spit dst (str/join "\n" (map column attrs))))
