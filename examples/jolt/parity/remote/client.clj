(require '[datalevin.core :as d] '[datalevin.kv :as kv]
         '[datalevin.jolt.remote-client :as remote])

(defn rejected? [type f]
  (try (f) false (catch Exception e (= type (:error (ex-data e))))))

(let [[port phase] *command-line-args*
      address (str "@127.0.0.1:" port "/")
      owner (str "dtlv://writer:test-only-password" address)
      reader (str "dtlv://reader:read-only-password" address)
      schema {:person/name {:db/valueType :db.type/string :db/unique :db.unique/identity}
              :person/score {:db/valueType :db.type/long}}
      query '[:find ?score . :in $ ?name
              :where [?e :person/name ?name] [?e :person/score ?score]]]
  (assert (rejected? :remote/auth #(d/get-conn (str "dtlv://writer:bad-password" address "people"))))
  (assert (rejected? :remote/permission #(d/get-conn (str owner "ungranted"))))
  (with-open [conn (d/get-conn (str owner "people") schema)]
    (case phase
      "seed"
      (let [report (d/transact! conn [{:db/id -1 :person/name "Ada" :person/score 10}])]
        (assert (= 2 (count (:tx-data report))))
        (assert (nil? (d/q query (:db-before report) "Ada")))
        (assert (= 10 (d/q query (:db-after report) "Ada")))
        (with-open [peer (d/get-conn (str reader "people"))]
          (let [prepared (d/prepare-q @conn query)
                old @peer
                eid (d/entid old [:person/name "Ada"])]
            (assert (= 10 (d/execute-prepared prepared ["Ada"])))
            (assert (rejected? :prepared/query-inputs #(d/execute-prepared prepared [])))
            (assert (rejected? :remote/handle #(remote/call! peer :execute-q 1 ["Ada"])))
            (assert (rejected? :remote/unsupported #(remote/call! peer :open-host-file "/dev/null")))
            (assert (rejected? :remote/permission
                               #(d/transact-ack! peer [[:db/add eid :person/score 1]])))
            (d/with-transaction [tx conn]
              (d/transact! tx [[:db/add eid :person/score 11]])
              (assert (= 11 (d/q query @tx "Ada")))
              (d/abort-transact tx))
            (assert (= 10 (d/execute-prepared prepared ["Ada"])))
            (d/with-transaction [tx conn]
              (d/transact! tx [[:db/add eid :person/score 12]])
              (assert (= 12 (d/q query @tx "Ada"))))
            (assert (= 10 (d/q query old "Ada")))
            (assert (= 12 (d/q query @peer "Ada") (d/execute-prepared prepared ["Ada"])))
            (assert (= 12 (:person/score (d/entity @conn eid))))
            (d/with-db conn #(assert (= 12 (d/q query % "Ada")))))))
      "disconnect"
      (d/with-transaction [tx conn]
        (d/transact! tx [[:db/add [:person/name "Ada"] :person/score 77]])
        (assert (= 77 (d/q query @tx "Ada")))
        (println "JOLT-REMOTE-DISCONNECT-STAGED")
        (flush)
        (loop [] (Thread/sleep 1000) (recur)))
      "reopen" (assert (= 12 (d/q query @conn "Ada"))))
    (assert (= :strict (:durability-profile (kv/txlog-watermarks (d/datalog-kv conn)))))
    (assert (= 1 (d/count-datoms @conn nil :person/name nil)))
    (assert (= ["Ada"] (mapv :v (d/datoms @conn :ave :person/name))))
    (assert (= [12] (mapv :v (d/index-range @conn :person/score 11 13)))))
  (let [kv (d/open-kv (str owner "kv"))]
    (try
      (when (= phase "seed")
        (d/open-dbi kv "payload")
        (d/open-dbi kv "opaque")
        (d/transact-kv kv "opaque" [[:put "bytes" (byte-array [0 42 -1])]] :string :bytes)
        (d/transact-kv kv "payload" [[:put "a" [1]] [:put "b" [2]]] :string :data)
        (assert (try
                  (d/transact-kv kv "payload"
                                 [[:put "new" [7]] [:put "b" [4] #{:nooverwrite}]] :string :data)
                  false
                  (catch Exception _ true)))
        (assert (nil? (d/get-value kv "payload" "new" :string :data)))
        (let [peer (d/open-kv (str reader "kv"))]
          (try
            (assert (rejected? :remote/permission
                               #(d/transact-kv peer "payload" [[:put "b" [3]]] :string :data)))
            (assert (= [1] (d/execute-prepared (d/prepare-get-value peer "payload" :string :data) "a")))
            (finally (d/close-kv peer))))
        (d/update-kv kv "payload" "a" conj :string :data 3)
        (assert (try
                  (d/update-kv kv "payload" "a" (fn [_] (throw (ex-info "callback abort" {}))) :string :data)
                  false
                  (catch Exception e (= "callback abort" (ex-message e))))))
      (assert (= [["a" [1 3]] ["b" [2]]] (d/get-range kv "payload" [:closed "a" "b"] :string :data)))
      (assert (= [1 3] (d/get-value kv "payload" "a" :string :data)))
      (assert (= [0 42 -1] (vec (d/get-value kv "opaque" "bytes" :string :bytes))))
      (assert (= :relaxed (:durability-profile (kv/txlog-watermarks kv))))
      (finally (d/close-kv kv)))))
(println "JOLT-REMOTE-CLIENT-VERIFIED" (second *command-line-args*))
