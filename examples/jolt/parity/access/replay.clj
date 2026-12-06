(require '[clojure.edn :as edn] '[clojure.java.io :as io] '[datalevin.core :as d]
         '[datalevin.jolt.query :as query])

(defn- emit-callback [name args counter]
  (if (#{:fulltext :vector} name)
    (update args (dec (count args)) assoc
            (if (= name :vector) :vec-filter :doc-filter)
            (fn [_] (vswap! counter inc) true))
    args))

(defn- capture [name form db args adaptive?]
  (let [callbacks (volatile! 0)
        scanned (volatile! nil)
        methods query/*access-methods*
        start (System/nanoTime)
        actual (binding [query/*access-methods* (if adaptive? methods #{})
                         query/*access-observer* #(vreset! scanned (:visited %))]
                 (vec (apply d/q form db (emit-callback name args callbacks))))
        elapsed (/ (- (System/nanoTime) start) 1e6)]
    {:rows actual :callbacks @callbacks :source-candidates @scanned :elapsed-ms elapsed}))

(defn- equal-ordered? [name expected actual]
  (and (= (count expected) (count actual))
       (every? true?
               (map (fn [a b]
                      (case name
                        :ave (= a b)
                        :fulltext (and (= ((juxt first last) a) ((juxt first last) b))
                                       (< (Math/abs (- (second a) (second b))) 1e-12))
                        :vector (and (= ((juxt first last) a) ((juxt first last) b))
                                     (< (Math/abs (- (second a) (second b))) 1e-6))))
                    expected actual))))

(defn- unordered-window? [name {:keys [records keep-every fanout limit]} rows]
  (let [tags (into #{} (map #(str "tag-" %)) (range fanout))]
    (and (#{:control :idoc} name) (= limit (count rows) (count (set rows)))
         (every? (fn [[e tag]] (and (integer? e) (<= 1 e records)
                                    (zero? (rem e keep-every)) (contains? tags tag)))
                 rows))))

(defn- verify [root db receipt cases]
  (let [out (str root "/jolt-results.ednl")]
    (with-open [out (io/writer out)]
      (binding [*out* out]
        (doseq [{:keys [name query args baseline adaptive] :as jvm} cases]
          (let [normal (capture name query db args false)
                selected (capture name query db args true)
                ordered? (#{:ave :fulltext :vector} name)
                plan (apply d/explain {} query db args)
                expected-mode (if ordered? :adaptive-top-k :adaptive-limit)
                ok? (and
                      (= expected-mode (get-in plan [:selected-plan-alternative :mode]))
                      (pos? (or (:source-candidates selected) 0))
                      (if ordered?
                        (and (= (:rows normal) (:rows selected))
                             (equal-ordered? name baseline (:rows normal))
                             (equal-ordered? name adaptive (:rows selected)))
                        (every? #(unordered-window? name (:options receipt) %)
                                [baseline adaptive (:rows normal) (:rows selected)]))
                      (if (#{:fulltext :vector} name)
                        (< (:callbacks selected) (:callbacks normal))
                        true))]
            (prn {:name name :ok? ok? :plan plan :conventional normal :adaptive selected :jvm jvm})))))))

(defn replay [root]
  (with-open [queries (io/reader (str root "/queries.ednl"))]
    (let [[receipt & cases] (map edn/read-string (line-seq queries))
          path (str root "/jolt-db")
          options (:db-options receipt)]
      (when-not (= "1" (System/getenv "DATALEVIN_ACCESS_REUSE"))
        (let [conn (d/create-conn path (:schema receipt) options)]
          (try
            (with-open [data (io/reader (str root "/entities.ednl"))]
              (doseq [batch (partition-all 500 (line-seq data))]
                (d/transact! conn (mapv edn/read-string batch))))
            (finally (d/close conn)))))
      (let [reopened (d/get-conn path)]
        (try
          (verify root (d/db reopened) receipt cases)
          (finally (d/close reopened))))))
  (with-open [results (io/reader (str root "/jolt-results.ednl"))]
    (let [rows (mapv edn/read-string (line-seq results))]
      (doseq [{:keys [name ok? plan conventional adaptive]} rows]
        (prn {:name name :ok? ok? :method (get-in plan [:selected-plan-alternative :method])
              :conventional (dissoc conventional :rows) :adaptive (dissoc adaptive :rows)}))
      (when-not (and (= 5 (count rows)) (every? :ok? rows))
        (throw (ex-info "Access-path parity failed" {:results (str root "/jolt-results.ednl")})))
      (println "ACCESS-PATH-VERIFIED" (count rows)))))

(replay (System/getenv "DATALEVIN_ACCESS_FIXTURE"))
