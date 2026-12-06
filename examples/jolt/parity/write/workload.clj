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
      (with-open [db (d/open-kv dir)]
        (d/open-dbi db "test")
        (mapv (fn [slot] [slot (d/get-value db "test" (id 42 slot) :string :data)]) slots))
      (with-open [conn (d/get-conn dir)]
        (let [db @conn]
          (mapv (fn [slot]
                  (let [eid (d/entid db [:person/id (id 42 slot)])]
                    [slot (when eid (select-keys (d/entity db eid)
                                                [:person/id :person/first-name :person/last-name :person/age]))]))
                slots))))))

(defn run! [out task batch threads n profile mixed & [image]]
  (let [opts (cond-> {:base-dir out :f task :batch batch :threads threads :total n :report 0 :seed 42}
               profile (assoc :durability-profile profile))
        mixed-options (cond-> {:f task :initial-total n :total mixed :report 0 :seed 42}
                        profile (assoc :durability-profile profile))]
    (when-not image (w/write opts))
    (let [measurement (:measurement (edn/read-string (slurp (str out "/results.edn"))))
          target (or image (:target measurement))
          kind (if (.startsWith task "kv") :kv :datalog)
          read-state #(samples kind target n)
          after-write (read-state)
          observed (atom nil)]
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
                      :after-write after-write
                      :mixed (some-> @observed (select-keys [:writes :requests :threads :batch :task :seed]))
                      :after-mixed (when (pos? mixed) (read-state))}]
        (spit (str out "/verified.edn") (pr-str evidence))
        (println "ORIGINAL-WRITE-VERIFIED" task batch threads n mixed)))))
