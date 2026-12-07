(ns datalevin.jolt.query-source)

(defprotocol ReadOnlyQuerySource
  "An immutable native snapshot with a physical query evaluator."
  (run-query [source query args]))

(defprotocol CountQuerySource
  "An immutable source that can count projected tuples without constructing them."
  (count-query-rows [source query]))
