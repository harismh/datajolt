(ns stats-jolt
  (:refer-clojure :exclude [run!])
  (:require [datalevin.core :as d]
            [datalevin.jolt.columns :as columns]
            [jolt.ffi :as ffi]))

(ffi/load-library {:darwin (System/getenv "STATS_RSS_LIBRARY")})
(ffi/defcfn resident "stats_resident_bytes" [] :size_t)
(ffi/defcfn highwater "stats_rss_highwater_bytes" [] :size_t)

(defn run! [db-path workload output sha]
  (with-open [db (columns/open-db db-path)]
    (stats-series/capture! workload output sha (fn [] nil) (fn [form] (d/count-query form db))
                           resident highwater)))
