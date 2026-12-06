(require '[datalevin.core :as d]
         '[datalevin.server :as server])

(let [[mode port root] *command-line-args*
      port (Integer/parseInt port)]
  (case mode
    "serve"
    (let [owner (server/create {:host "127.0.0.1" :port port :root root})]
      (try
        (server/start owner)
        (println "PINNED-JVM-REMOTE" port)
        (flush)
        (.read System/in)
        (finally (server/stop owner))))
    "probe"
    (try
      (with-open [conn (d/get-conn (str "dtlv://datalevin:datalevin@127.0.0.1:" port "/probe")
                                  nil {:client-opts {:time-out 1500 :pool-size 1}})]
        (throw (ex-info "Unexpected interoperability" {:unexpected true})))
      (catch Exception e
        (when (:unexpected (ex-data e)) (throw e))
        (prn {:native-peer :jolt :jvm-client :rejected :message (ex-message e)})))))
(shutdown-agents)
