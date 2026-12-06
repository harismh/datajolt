(require '[datalevin.core :as d])
(let [port (System/getenv "TRACE_PORT")
      uri (str "dtlv://datalevin:datalevin@127.0.0.1:" port "/"
               (or (System/getenv "TRACE_DB") "probe"))
      schema {:trace/id {:db/valueType :db.type/string :db/unique :db.unique/identity}
              :trace/value {:db/valueType :db.type/long}}]
  (with-open [conn (d/get-conn uri schema)]
    (let [ack (d/transact! conn [{:trace/id "one" :trace/value 1}
                                 {:trace/id "two" :trace/value 2}])
          rows (d/q '[:find ?name ?value :where [?e :trace/id ?name]
                      [?e :trace/value ?value]] @conn)
          receipt {:ack-tx-datoms (count (:tx-data ack)) :rows (count rows)}]
      (assert (= 4 (:ack-tx-datoms receipt)))
      (assert (= #{["one" 1] ["two" 2]} rows))
      (spit (System/getenv "TRACE_RESULT") (pr-str receipt))
      (println "JVM-REMOTE-WRITE-TRACE-VERIFIED" (pr-str receipt)))))
(shutdown-agents)
