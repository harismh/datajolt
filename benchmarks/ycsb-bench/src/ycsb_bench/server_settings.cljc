(ns ycsb-bench.server-settings)

(def defaults
  {:server-mode :process :server-heap-mb 4096
   :server-transaction-threads 16 :server-background-threads 4
   :server-transaction-lock-timeout-ms 1000 :server-startup-timeout-ms 120000})
