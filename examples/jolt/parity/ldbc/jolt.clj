(require '[clojure.edn :as edn]
         '[datalevin.core :as d])

(defn checked [condition details]
  (when-not condition (throw (ex-info "LDBC parity check failed" details))))

(defn capture [db {:keys [id inputs query jvm]}]
  (try
    (let [rows (apply d/q query db inputs)
          expected (:rows jvm)]
      {:id id :status :returned :rows rows
       :matches-projected-jvm (and (= (count expected) (count rows))
                                   (= (set expected) (set rows)))})
    (catch Exception ex
      {:id id :status :blocked :message (ex-message ex)})))

(defn unmodified-is5 [scratch schema facts cases]
  (let [attributes #{:message/id :message/hasCreator :person/id
                     :person/firstName :person/lastName}
        case (first (filter #(= :is5 (:id %)) cases))
        path (str scratch "/is5-jolt")
        writer (d/create-conn path (select-keys schema attributes))]
    (try
      (d/transact! writer (filterv #(attributes (nth % 2)) facts))
      (finally (d/close writer)))
    (let [reader (d/get-conn path)]
      (try (capture (d/db reader) case) (finally (d/close reader))))))

(let [output (System/getenv "LDBC_PARITY_OUTPUT")
      scratch (System/getenv "LDBC_PARITY_SCRATCH")
      {:keys [schema facts cases instant-attributes]}
      (edn/read-string (slurp (str output "/projected-input.edn")))
      typed (reduce #(assoc-in %1 [%2 :db/valueType] :db.type/instant)
                    schema instant-attributes)
      typed-error (try
                    (let [conn (d/create-conn (str scratch "/typed-jolt") typed)]
                      (d/close conn)
                      nil)
                    (catch Exception ex (ex-message ex)))
      path (str scratch "/projected-jolt")
      conn (d/create-conn path schema)]
  (checked (string? typed-error) {:typed-error typed-error})
  (try (d/transact! conn facts) (finally (d/close conn)))
  (let [conn (d/get-conn path)]
    (try
      (let [db (d/db conn)
            rows (mapv #(capture db %) cases)
            matches (filter #(= :returned (:status %)) rows)
            exact (unmodified-is5 scratch schema facts cases)
            auxiliary (into {} (map #(vector % (boolean (ns-resolve 'datalevin.core %))))
                            '[create-conn get-conn transact! fill-db datom pull pull-many
                              datoms index-range entity])]
        (checked (= 21 (count rows)) {:cases (count rows)})
        (checked (= #{:is1 :is5} (set (map :id matches))) {:actual matches})
        (checked (every? :matches-projected-jvm matches) {:actual matches})
        (checked (= #{[4398046518478 "George" "Wilson"]} (:rows exact)) {:exact exact})
        (spit (str output "/jolt-rows.edn")
              (pr-str {:native-fact-count (count (d/datoms db :eav))
                       :original-schema-error typed-error
                       :unmodified-is5 exact
                       :auxiliary-public-vars auxiliary :cases rows}))
        (println "LDBC-JOLT-OK" (count rows) (count matches)))
      (finally (d/close conn)))))
