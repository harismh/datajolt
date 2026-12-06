(ns search-score-order
  (:require [datalevin.jolt.wand :as wand]))

;; Reduced from the JVM score trace for "how to be a good kisser".
;; Both documents have the same frequencies and norm. The intervening posting
;; changes the order in which the scorer replaces the two term bounds.
(def terms
  {"good" {:df 1026 :mw (float 0.023255814)
           :postings (fn [] [[2093 1 273] [3137 1 273]])}
   "how"  {:df 1236 :mw (float 0.010989011)
           :postings (fn [] [[2093 1 273] [2094 1 882] [3137 1 273]])}})

(assert (= [[0.003462881706979353 2093] [0.0034628817069793523 3137]]
           (wand/rank {"how" 1 "good" 1 "kisser" 1} 3344 terms 2)))
