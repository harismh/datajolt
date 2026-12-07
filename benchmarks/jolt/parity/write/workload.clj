(ns write-parity
  (:require [clojure.edn :as edn]
            [datalevin-bench.core :as w]
            [datalevin-bench.harness :as h]
            [datalevin.core :as d]))

(defn- samples [kind dir total]
  (let [id (ns-resolve 'datalevin-bench.core 'person-id)
        slots (vec (distinct (concat (range 1 17)
                                     (map #(max 1 (quot (* total %) 16)) (range 1 33)))))]
    (if (= kind :kv)
      (let [db (d/open-kv dir)]
        (try
          (d/open-dbi db w/max-write-dbi)
          (mapv (fn [slot] [slot (d/get-value db w/max-write-dbi (id 42 slot) :string :data)]) slots)
          (finally (d/close-kv db))))
      (with-open [conn (d/get-conn dir)]
        (let [db @conn]
          (mapv (fn [slot]
                  (let [eid (d/entid db [:person/id (id 42 slot)])]
                    [slot (when eid (select-keys (d/entity db eid)
                                                [:person/id :person/first-name :person/last-name :person/age]))]))
                slots))))))

(defn- verify-pure-samples [kind total rows]
  (let [record (ns-resolve 'datalevin-bench.core 'person-record)
        encode (ns-resolve 'datalevin-bench.core (if (= kind :kv) 'person-value 'datalog-person))]
    (doseq [[slot actual] rows]
      (let [expected (when (and (even? slot) (<= slot (* 2 total)))
                       (encode (record 42 slot (quot slot 2))))]
        (when-not (= actual expected)
          (throw (ex-info "Reopened person differs from the original generator" {:slot slot})))))))

(defn run! [out task batch threads n profile mixed & [image kv-policy]]
  (let [opts (cond-> {:base-dir out :f task :batch batch :threads threads :total n :report 0 :seed 42}
               profile (assoc :durability-profile profile)
               kv-policy (assoc :kv-non-durable-profile kv-policy))
        mixed-options (cond-> {:f task :initial-total n :total mixed :report 0 :seed 42}
                        profile (assoc :durability-profile profile))]
    (when-not image (w/write opts))
    (let [measurement (:measurement (edn/read-string (slurp (str out "/results.edn"))))
          target (or image (:target measurement))
          kind (if (.startsWith task "kv") :kv :datalog)
          read-state #(samples kind target n)
          after-write (read-state)
          observed (atom nil)]
      (verify-pure-samples kind n after-write)
      (when (pos? mixed)
        (let [show h/print-result!]
          (with-redefs [h/print-result! (fn [phase result & header]
                                          (reset! observed result)
                                          (show phase result (if (seq header) (first header) true)))]
            (w/mixed (assoc mixed-options :dir target)))))
      (let [evidence {:engine (System/getenv "WRITE_ENGINE")
                      :revision (System/getenv "WRITE_REVISION")
                      :input opts
                      :pure (select-keys measurement [:writes :requests :threads :batch :task :seed])
                      :configuration (get-in measurement [:storage :configuration])
                      :durability (select-keys measurement [:durability-profile :kv-non-durable-profile])
                      :after-write after-write
                      :mixed (some-> @observed (select-keys [:writes :requests :threads :batch :task :seed]))
                      :after-mixed (when (pos? mixed) (read-state))}]
        (spit (str out "/verified.edn") (pr-str evidence))
        (println "ORIGINAL-WRITE-VERIFIED" task batch threads n mixed)))))
