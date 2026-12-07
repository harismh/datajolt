(ns datalevin.jolt.prepared
  "Reusable readers for local Jolt database and KV operations.")

(deftype PreparedRead [run view-run]
  clojure.lang.IFn
  (invoke [_ input] (run input)))

(defn prepared-read
  ([run] (PreparedRead. run nil))
  ([run view-run] (PreparedRead. run view-run)))

(defn execute
  ([^PreparedRead operation input] (.invoke operation input))
  ([^PreparedRead operation view input]
   (if-let [f (.-view-run operation)]
     (f view input)
     (throw (ex-info "Prepared read does not support an explicit view" {:type :prepared/no-view})))))
