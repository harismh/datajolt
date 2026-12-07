# Original JOB CSV reader

The Jolt and original JVM `fc56446e29e0384e4ce5e373c29b6c524c263255` loaded all 113 named query forms and all 21 table constructors. The probe compared up to the first 512 datoms from each original table, plus quotes, escaped backslashes, multiline fields, CRLF, custom delimiters, empty fields, Unicode and a field crossing the 65,536-character read boundary. The two complete EDN receipts contained 399,010 identical bytes with SHA-256 `10ba5d0e30ff8a4b8bdd7840a857ae9049b615b228a55d616ecbc482f5218f57`.

Point `JOB_CSV` at the unmodified IMDb CSV directory, set `JOB_READER_RECEIPT` to a separate filename per runtime, and load [reader.clj](reader.clj) in each REPL with the engine and `benchmarks/JOB-bench/src` on the classpath. The full original loader reads a `data` directory in the current working directory and writes its database into `db`.
