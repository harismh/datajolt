(require '[datalevin.core :as d]
         '[datalevin.jolt.remote-client :as remote]
         '[datalevin.jolt.remote-wire :as wire])
(import '[java.util.concurrent CountDownLatch TimeUnit])

(let [[uri] *command-line-args*
      opts {:client-opts {:pool-size 8 :time-out 10000}}
      connect! (ns-resolve 'datalevin.jolt.remote-client 'connect!)
      connect @connect!
      peers (atom [])]
  (with-redefs-fn
    {connect! (fn [& args]
                (when (= 2 (count @peers)) (throw (ex-info "test failure" {})))
                (let [session (apply connect args)]
                  (swap! peers conj session)
                  session))}
    (fn []
      (assert (try (d/open-kv uri opts) false (catch Exception e (= "test failure" (ex-message e)))))))
  (assert (= 2 (count @peers)))
  (doseq [session @peers] (assert (not @(.-live session))))
  (with-open [handle (d/open-kv uri opts)]
    (d/open-dbi handle "records")
    (d/transact-kv handle "records" [[:put "a" ["before"]]] :string :data)
    (let [prepared (d/prepare-get-value handle "records" :string :data)
          entered (CountDownLatch. 8)
          start (CountDownLatch. 1)
          sockets (atom #{})
          write! wire/write!]
      (assert (= ["before"] (d/execute-prepared prepared "a")))
      (with-redefs [wire/write!
                    (fn [streams request]
                      (when (= :get-first-n (:op request))
                        (swap! sockets conj (:out streams))
                        (.countDown entered)
                        (assert (.await start 10 TimeUnit/SECONDS)))
                      (write! streams request))]
        (let [jobs (doall (repeatedly 8 #(future (d/get-first-n handle "records" 1 [:all] :string :data))))]
          (try
            (assert (.await entered 10 TimeUnit/SECONDS))
            (assert (= 8 (count @sockets)))
            (finally (.countDown start)))
          (assert (every? #(= [["a" ["before"]]] (deref % 10000 ::timeout)) jobs))))
      (assert (try
                (d/get-first-n handle "records" 1 [:unknown] :string :data)
                false (catch Exception e (= :remote/server (:error (ex-data e))))))
      (assert (= :transacted (d/update-kv handle "records" "a" conj :string :data "after")))
      (assert (= ["before" "after"] (d/execute-prepared prepared "a")))
      (assert (= [["a" ["before" "after"]]]
                 (d/get-first-n handle "records" 1 [:all] :string :data)))))
  (with-open [again (d/open-kv uri opts)]
    (assert (= ["before" "after"] (d/get-value again "records" "a" :string :data)))))
(println "RANGE-POOL-VERIFIED 8")
(shutdown-agents)
