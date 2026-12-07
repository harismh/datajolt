(require '[datalevin.core :as d]
         '[datalevin.protocol :as protocol]
         '[datalevin.server :as server])
(let [frames (atom [])
      writer-var (ns-resolve 'datalevin.protocol 'write-message-bf)
      original-writer @writer-var
      uri (str "dtlv://datalevin:datalevin@127.0.0.1:"
               (System/getenv "TRACE_PORT") "/probe")
      schema {:trace/id {:db/valueType :db.type/string :db/unique :db.unique/identity}
              :trace/value {:db/valueType :db.type/long}}
      capture (fn []
                (let [srv (server/create {:host "127.0.0.1"
                                          :port (Integer/parseInt (System/getenv "TRACE_PORT"))
                                          :root (System/getenv "TRACE_ROOT")})]
                  (try
                    (server/start srv)
                    (with-open [conn (d/get-conn uri schema)]
                      (let [ack (d/transact! conn [{:trace/id "one" :trace/value 1}
                                                   {:trace/id "two" :trace/value 2}])
                            rows (d/q '[:find ?name ?value :where [?e :trace/id ?name]
                                        [?e :trace/value ?value]] @conn)
                            result {:ack-tx-datoms (count (:tx-data ack)) :rows (count rows)}]
                        (assert (= 4 (:ack-tx-datoms result)))
                        (assert (= #{["one" 1] ["two" 2]} rows))
                        result))
                    (finally (server/stop srv)))))
      result
      (with-redefs-fn
        {writer-var (fn [bf msg fmt wire-opts]
                      (let [start (.position ^java.nio.ByteBuffer bf)
                            value (original-writer bf msg fmt wire-opts)
                            end (.position ^java.nio.ByteBuffer bf)]
                        (swap! frames conj {:thread (.getName (Thread/currentThread))
                                            :message-type (:type msg)
                                            :bytes (- end start)})
                        value))}
        capture)]
  (spit (System/getenv "TRACE_RESULT") (pr-str {:result result :frames @frames}))
  (println "JVM-REMOTE-FRAME-TRACE-VERIFIED" (pr-str result) "frames" (count @frames)))
(shutdown-agents)
