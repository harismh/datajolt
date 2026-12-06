(let [[run-script root output] *command-line-args*]
  (binding [*command-line-args* nil] (load-file run-script))
  (let [audit-reopen (resolve 'audit-reopen)
        actual (audit-reopen {} root 11072 15011)]
    (spit output (str (pr-str actual) "\n"))
    (prn actual)))
