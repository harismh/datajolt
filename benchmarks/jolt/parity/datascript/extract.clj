(require '[clojure.java.io :as io] '[clojure.walk :as walk])

(let [[source-file output-dir] *command-line-args*
      forms (with-open [r (java.io.PushbackReader. (io/reader source-file))]
              (doall (take-while #(not= ::eof %) (repeatedly #(read {:eof ::eof :read-cond :allow} r)))))
      defs (into {} (for [f forms :when (and (seq? f) (#{'def 'defn 'defn-} (first f)))]
                      [(second f) f]))
      reads '[q1 q2 q2-switch q3 q4 q5 qpred1 qpred2]
      graphs '[rules-wide-3x3 rules-wide-5x3 rules-wide-7x3 rules-wide-4x6
               rules-long-10x3 rules-long-30x3 rules-long-30x5]
      writes '[init add-1 add-5 add-all retract-5]
      symbols (fn [form] (set (filter symbol? (tree-seq coll? seq form))))
      names (mapv #(vector % :read) reads)
      emit (fn [form]
             (walk/postwalk-replace
              {'core/bench 'do 'core/bench-10 'do 'core/people20k 'people
               'd/close-db 'record-close!} form))]
  (doseq [[name kind] (concat names (map #(vector % :graph) graphs) (map #(vector % :write) writes))]
    (let [f (defs name)
          uses (symbols f)
          setup (case kind
                  :read (filter uses '(db100k-1 db100k-2 db100k-2s db100k-3
                                              db100k-4 db100k-5 db100k-p1 db100k-p2))
                  :graph (concat (filter uses '[wide-db long-db]) '[bench-rules])
                  :write [])
          cap (and (= kind :write) (not= name 'retract-5))
          ;; Capture the output of the actual retraction reduce before the
          ;; source closes its original db value.
          body (if (= name 'retract-5)
                 (walk/postwalk (fn [x] (if (and (seq? x) (= 'core/bench-10 (first x)))
                                          (list 'record-write! (second x)) (if (= 'shuffle x) 'retract-order x))) f) f)
          all (concat [(defs 'schema) (defs 'in-memory-opts)] (map defs setup) [body])]
      (when-not (every? some? all) (throw (ex-info "Missing source definition" {:case name})))
      (spit (io/file output-dir (str name ".clj"))
            (str "(require '[datalevin.core :as d] '[clojure.edn :as edn])\n"
                 "(load-file (System/getenv \"DS_PROBE\"))\n"
                 "(def write-at-close? " cap ")\n"
                 (when (not= kind :graph) "(def people (edn/read-string (slurp (System/getenv \"DS_PEOPLE\"))))\n")
                 (apply str (map #(str (pr-str (emit %)) "\n") all))
                 (pr-str (list 'record-answer! (str name) kind (list name))) "\n")))))
