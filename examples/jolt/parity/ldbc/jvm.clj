(require '[clojure.edn :as edn]
         '[clojure.walk :as walk]
         '[datalevin.core :as d]
         '[ldbc-snb-bench.core :as bench]
         '[ldbc-snb-bench.queries.interactive :as ic]
         '[ldbc-snb-bench.queries.short :as is]
         '[ldbc-snb-bench.schema :as schema])

(defn epoch-value [v]
  (walk/postwalk #(if (instance? java.util.Date %) (.getTime %) %) v))

(defn bounded [limit rows]
  (let [sample (vec (take (inc limit) rows))]
    (assert (<= (count sample) limit) "Official extraction exceeded cap")
    sample))

(def seed-lookups
  [[:person/id 100] [:person/id 6597069770569] [:person/id 37383395345539]
   [:message/id 1099512606636] [:message/id 2336466814835]
   [:message/id 1924145711817] [:message/id 2336466712193]])

(def follow
  #{:person/isLocatedIn :place/isPartOf :message/hasCreator
    :message/replyOf :message/isContainedIn :message/isLocatedIn
    :forum/hasModerator :knows/person1 :knows/person2})

(defn extract [db]
  (let [seeds (mapv (fn [[a v]]
                      (let [rows (bounded 1 (d/datoms db :ave a v))]
                        (assert (= 1 (count rows)) (pr-str [a v]))
                        (:e (first rows))))
                    seed-lookups)
        friend (nth seeds 2)
        outgoing (bounded 64 (d/datoms db :ave :knows/person1 (first seeds)))
        friend-edges (keep (fn [edge]
                            (when (seq (take 1 (d/datoms db :eav (:e edge)
                                                        :knows/person2 friend)))
                              (:e edge)))
                          outgoing)]
    (loop [todo (into seeds friend-edges) seen #{} facts []]
      (assert (<= (count seen) 64) "Official entity cap exceeded")
      (if-let [e (peek todo)]
        (if (seen e)
          (recur (pop todo) seen facts)
          (let [rows (bounded 96 (d/datoms db :eav e))]
            (recur (into (pop todo) (keep #(when (follow (:a %)) (:v %)) rows))
                   (conj seen e)
                   (into facts (map #(vector :db/add (:e %) (:a %) (:v %))) rows))))
        {:entities (count seen) :outgoing-edges-examined (count outgoing)
         :seed-lookups seed-lookups :typed-facts (vec (sort-by pr-str facts))}))))

(defn capture [db query-def]
  (let [{:keys [name query rules params param-fn]} query-def
        id (keyword (.toLowerCase name java.util.Locale/ROOT))
        sample (get bench/sample-params id)
        bound (if param-fn (param-fn sample) sample)
        inputs (into (if rules [rules] []) (map bound params))
        result (try {:status :returned :rows (:rows (bench/run-query db query-def sample))}
                    (catch Exception ex {:status :error :message (ex-message ex)}))]
    {:id id :inputs inputs :query query :sample sample :jvm result
     :sf1-count (bench/sample-result-counts id)}))

(let [[official-path scratch-dir output-path oracle-path] *command-line-args*
      conn (d/get-conn official-path)
      slice (try (extract (d/db conn)) (finally (d/close conn)))
      small (d/create-conn scratch-dir schema/schema)]
  (try
    (d/transact! small (:typed-facts slice))
    (let [oracle (edn/read-string (slurp oracle-path))
          cases (mapv #(capture (d/db small) %) (concat ic/all-queries is/all-queries))
          projected-schema (into {} (map (fn [[k spec]]
                                           [k (if (= :db.type/instant (:db/valueType spec))
                                                (assoc spec :db/valueType :db.type/long)
                                                spec)])) schema/schema)
          evidence (assoc slice :typed-schema schema/schema :cases cases)
          projection {:schema projected-schema :facts (epoch-value (:typed-facts slice))
                      :instant-attributes (vec (sort (keys (filter (fn [[_ spec]]
                                                                     (= :db.type/instant (:db/valueType spec)))
                                                                   schema/schema))))
                      :cases (mapv #(epoch-value (select-keys % [:id :inputs :query :jvm])) cases)}]
      (assert (= (into {} (map (fn [[name rows]]
                                  [(keyword (.toLowerCase name java.util.Locale/ROOT)) (count rows)]))
                       oracle)
                 bench/sample-result-counts))
      (assert (= (set (keys bench/sample-params)) (set (map :id cases))) (pr-str (map :id cases)))
      (assert (= #{:ic10} (set (map :id (filter #(= :error (get-in % [:jvm :status])) cases)))))
      (spit (str output-path "/typed-jvm.edn") (pr-str evidence))
      (spit (str output-path "/projected-input.edn") (pr-str projection))
      (println "LDBC-JVM-OK" (count cases) (:entities slice) (count (:typed-facts slice))))
    (finally (d/close small))))
