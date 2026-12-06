(ns datalevin.jolt.query-source)

(defprotocol ReadOnlyQuerySource
  "An immutable native snapshot with a physical query evaluator."
  (run-query [source query args]))
