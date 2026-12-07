(require '[clojure.java.io :as io]
         '[datalevin.core :as d]
         '[datalevin.protocol :as protocol]
         '[datalevin.server :as server])

(let [[mode argument root] *command-line-args*
      port (when (#{"serve" "probe"} mode) (Integer/parseInt argument))]
  (case mode
    "serve"
    (let [owner (server/create {:host "127.0.0.1" :port port :root root})]
      (try
        (server/start owner)
        (println "PINNED-JVM-REMOTE" port)
        (flush)
        (.read System/in)
        (finally (server/stop owner))))
    "decode"
    (let [bytes (java.nio.file.Files/readAllBytes (.toPath (io/file argument)))
          reply (protocol/read-nippy-bf (java.nio.ByteBuffer/wrap bytes))]
      (assert (= :authentication-ok (:type reply)))
      (assert (uuid? (:client-id reply)))
      (println "JVM-TRANSIT-AUTHENTICATION-VERIFIED"))

    "probe"
    (try
      (with-open [conn (d/get-conn (str "dtlv://datalevin:datalevin@127.0.0.1:" port "/probe")
                                  nil {:client-opts {:time-out 1500 :pool-size 1}})]
        (throw (ex-info "Unexpected interoperability" {:unexpected true})))
      (catch Exception e
        (when (:unexpected (ex-data e)) (throw e))
        (prn {:native-peer :jolt :jvm-client :rejected :message (ex-message e)})))))
(shutdown-agents)
