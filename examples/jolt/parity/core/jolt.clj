(require '[datalevin.core :as d] '[clojure.edn :as edn] '[clojure.string :as str])
(def stage (System/getenv "PARITY_STAGE"))
(defn outcome [f] (try {:actual (f)} (catch Exception e {:error (.getMessage e)})))
(defn normalize [rows kind] (if (and (= kind :unordered) (coll? rows)) (vec (sort rows)) rows))
(defn sample [value] (if (coll? value) {:count (count value) :sample (vec (take 2 value))} {:value value}))
(defn replay [{:keys [id schema facts cases]}]
  (let [path (str stage "/jolt-" id)
        setup (outcome #(with-open [c (d/get-conn path schema)] (d/transact! c facts) true))]
    (if-let [error (:error setup)]
      {:fixture id :tx-inputs (count facts) :load-error error
       :cases (mapv (fn [{:keys [id jvm]}] {:id id :jvm (sample jvm) :status :load-failed}) cases)}
      (with-open [c (d/get-conn path)]
        {:fixture id :tx-inputs (count facts) :cases
         (mapv (fn [{:keys [id query arguments jvm kind members]}]
                 (let [r (outcome #(normalize (apply d/q query (d/db c) arguments) kind))]
                   (cond-> {:id id :jvm (sample jvm)
                            :status (cond (:error r) :query-error
                                          members (if (and (= (count jvm) (count (:actual r)) (count (set (:actual r))))
                                                           (every? members (:actual r))) :matched :different)
                                          (= (:actual r) jvm) :matched
                                          :else :different)}
                     (:error r) (assoc :error (:error r))
                     (contains? r :actual) (assoc :jolt (sample (:actual r)))))) cases)}))))
(defn audit! []
  (let [groups (edn/read-string (slurp (str stage "/cases.edn")))
        findings (mapv replay groups)
        api (into {} (for [sym '[create-conn get-conn q prepare-q open-kv open-dbi
                                 transact-kv prepare-get-value get-value new-search-engine
                                 search-index-writer write commit add-doc search fulltext schema opts explain analyze datom
                                 empty-db db-with fill-db with-transaction pull entity]]
                       [sym (boolean (ns-resolve 'datalevin.core sym))]))]
    (spit (str stage "/observations.ednl") (str (pr-str (assoc (edn/read-string (slurp (str stage "/search.edn"))) :public-vars api)) "\n"))
    (doseq [r findings] (spit (str stage "/observations.ednl") (str (pr-str r) "\n") :append true))
    ;; Reject any incorrect returned answer. New support for a formerly blocked
    ;; query is welcome; a previously matched fixture must continue to match.
    (let [expected (map edn/read-string (rest (str/split-lines (slurp "parity/core/observations.ednl"))))
          passed (fn [groups] (set (for [g groups c (:cases g) :when (= :matched (:status c))]
                                     [(:fixture g) (:id c)])))
          actual (passed findings)]
      (assert (every? actual (passed expected)))
      (assert (empty? (filter #(= :different (:status %)) (mapcat :cases findings)))))
    (println "JOLT-OBSERVED" (count findings) (frequencies (map :status (mapcat :cases findings))))))
