(require '[datalevin.constants :as c] '[datalevin.server :as server])
(let [[dir profile] *command-line-args*]
  (assert (#{"strict" "relaxed"} profile))
  (alter-var-root #'c/*datalog-wal?* (constantly true))
  (alter-var-root #'c/*datalog-wal-durability-profile* (constantly (keyword profile)))
  (let [owner (server/create {:host "127.0.0.1" :port 0 :root dir})
        port (.getPort ^java.net.InetSocketAddress
                       (.getLocalAddress (.-server-socket ^datalevin.server.Server owner)))]
    (try
      (server/start owner)
      (println "JVM-REMOTE" 1 port)
      (flush)
      (.read System/in)
      (finally (server/stop owner) (shutdown-agents)))))
