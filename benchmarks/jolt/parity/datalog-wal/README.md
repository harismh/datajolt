# Datalog WAL recovery

Native Jolt `3a41f0d1c863957f0c24bbf00204d6913cc13822` and JVM Datalevin
`fc56446e29e0384e4ce5e373c29b6c524c263255` committed an explicit two-entity Datalog transaction and were killed after acknowledgement under each of strict, relaxed and extra durability. Every new process returned `[[1 32] [2 64]]`, a count of two and the configured durability profile. A later explicit abort preserved both values. A single `fill-db` of another 4,100 datoms gave count 4,102, entity 1 value 32 and entity 4102 value 4099 in all six stores.

A separate native strict-WAL writer was killed after fsync and before DLMDB commit. The underlying native keys contained the original `{:x #{-1}}` and no second entity. Two successive public native opens both returned the complete committed pair. The runner injects this boundary only into its test process. [Process controller](recovery.py) · [Public operations](public.clj) · [Native write boundary](cut.jolt)

```sh
python3 benchmarks/jolt/parity/datalog-wal/recovery.py --jolt /path/to/jolt \
  --jvm-root /path/to/upstream --jvm-cp /path/to/classpath --output /path/to/scratch
```

Set `DATALEVIN_DLMDB_LIBRARY` to the local native DLMDB library. The runner checks the exact recovered EDN for each pair and prints `DATALOG-WAL-RECOVERY-OK` on success.
