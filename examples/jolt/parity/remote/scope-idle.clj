(require '[datalevin.core :as d]
         '[datalevin.server :as server]
         '[datalevin.jolt.remote-wire :as wire])

(defn check-scope! [mode delay-ms uri]
  (let [schema {:probe/value {:db/valueType :db.type/long}}
        c (d/get-conn uri schema)]
    (try
      (let [e (get-in (d/transact! c [{:db/id -1 :probe/value 1}]) [:tempids -1])
            outcome (try
                      (d/with-transaction [t c]
                        (d/transact! t [[:db/add e :probe/value 2]])
                        (Thread/sleep (parse-long delay-ms))
                        (:probe/value (d/entity @t e)))
                      (catch clojure.lang.ExceptionInfo ex (:error (ex-data ex))))]
        (case mode
          "commit" (assert (= 2 outcome (:probe/value (d/entity @c e))))
          "expire" (do
                     (assert (= :remote/transport outcome))
                     (assert (d/closed? c))
                     (assert (= :remote/closed
                                (try (d/db c)
                                     (catch clojure.lang.ExceptionInfo ex (:error (ex-data ex))))))))
        (with-open [reader (d/get-conn uri)]
          (assert (= (if (= "commit" mode) 2 1) (:probe/value (d/entity @reader e))))
          (d/transact! reader [[:db/add e :probe/value 3]])
          (assert (= 3 (:probe/value (d/entity @reader e))))))
      (finally (d/close c)))))

(let [[mode delay-ms & args] *command-line-args*]
  (if (= mode "serve")
    (with-redefs [wire/default-timeout-ms (parse-long delay-ms)]
      (apply server/-main args))
    (do
      (check-scope! mode delay-ms (System/getenv "JOLT_REMOTE_TEST_URI"))
      (println "REMOTE-SCOPE-VERIFIED" mode))))
