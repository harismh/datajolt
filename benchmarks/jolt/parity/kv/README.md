# Embedded key/value parity

The upstream JVM commit for these checks is `fc56446e29e0384e4ce5e373c29b6c524c263255`. All comparisons use public Datalevin operations on independent databases.

| Jolt commit | Check | Observed result |
| --- | --- | --- |
| `f6ce4a54` | Named DBIs, typed writes, duplicate rollback, prepared reads, ordered scans and 128 concurrent updates | The four complete outputs from the two seed and two fresh-process reopen runs have SHA-256 `0f8bb4caaea665cb27f49aa5a2d64013a29d5398069fa9224163dc66a1c982bb`. |
| `0d752431caac84d89f4a83c793b9224771b84b83` | Kill the writer after its cross-DBI write returns, then reopen in a new process | Jolt and JVM returned identical rows, durability settings and committed, applied and durable sequence numbers in all three profiles. Each sequence number was 4. |
| `8948e7e7f4fbcdb7775dc7b0647d48a17e7a1d0a` | Async success and failure callbacks, duplicate rollback, 128 further async writes and reopen | Both returned all 129 expected rows. The complete callback and row outputs have SHA-256 `83f4ff42f1eeb100c8454e6a2252593a8da61e756f567c21f206d81d1d50889b`. |

The kill test seeds two named DBIs. The next transaction deletes `old`, creates `new` with value 9, and sets `changed` to 10 in the other DBI while retaining `keep` with value 8. The checksums of the complete reopened outputs were as follows.

| Profile | SHA-256 on both runtimes |
| --- | --- |
| strict | `a696a163ff1b29dc23050bebfe67b22166fa8197579fa818303f29be72c85285` |
| relaxed | `f7e0359484e7fd2a84dcb8584acd23e7bbbd6ce36d72eb5ff5f1fb556ae9596f` |
| extra | `1d46f3b863cf0c2cf77e17e83e048f8cc05de4381044d71b6b98bb1170472cef` |

Two additional Jolt processes were killed inside a native write transaction. After the journal sync returned, an independent raw LMDB read still saw `old` and lacked `new`. Public reopen replayed the whole cross-DBI write and matched the JVM result. Killing a writer after the header and three body bytes left the previous rows intact. Public reopen truncated that incomplete frame to the previous length. A second fresh reopen returned identical rows in each case. Changing one byte inside a complete frame caused reopen to reject its checksum. These faults exercise process termination and controlled file damage.

To repeat the crash comparisons, build the original JVM classes, capture its `clojure -Spath -M:dev` output and set `DATALEVIN_DLMDB_LIBRARY` to the native DLMDB library.

```sh
python3 benchmarks/jolt/parity/kv/wal_recovery.py \
  --jolt /path/to/jolt --jvm-root /path/to/upstream \
  --jvm-cp /path/to/jvm.cp --output /tmp/kv-parity
```

The runner creates a fresh directory for every invocation. The ordinary and asynchronous checks are in [probe.clj](probe.clj) and [async.clj](async.clj). Full write throughput, YCSB and Wikipedia workloads have separate benchmark cards.
