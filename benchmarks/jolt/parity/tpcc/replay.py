#!/usr/bin/env python3
"""Replay the original TPC-C-derived generator, table loader, transactions and accounting checks."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

HERE = Path(__file__).resolve().parent
BRANCH = HERE.parents[3]
sys.path.insert(0, str(BRANCH / "benchmarks/jolt/full"))
from oracle import classpath_for, java_command

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("--jvm-root", required=True, type=Path)
p.add_argument("--jvm-cp", required=True, type=Path)
p.add_argument("--jolt", required=True, type=Path)
p.add_argument("--output", required=True, type=Path)
p.add_argument("--phase", choices=["input", "handlers", "warehouse", "driver"], required=True)
p.add_argument("--engine", choices=["both", "jvm", "jolt"], default="both")
p.add_argument("--warehouses", type=int, default=1)
p.add_argument("--threads", type=int, default=4)
p.add_argument("--transactions", type=int, default=100000)
p.add_argument("--warmup", type=int, default=1000)
a = p.parse_args()
remote = os.environ.get("TPCC_URI")
if remote and (a.engine == "both" or a.phase != "driver"):
    p.error("TPCC_URI requires --phase driver and one --engine with a dedicated fresh server seed")
if a.warehouses < 1:
    p.error("--warehouses must be positive")
upstream = a.jvm_root.resolve()
out = a.output.resolve()
out.mkdir(exist_ok=True, parents=True)
project = out / "project"
project.mkdir(exist_ok=True)
bench = Path("benchmarks/tpcc-bench/src")
host = Path("benchmarks/host-control/src")
paths = [BRANCH / "src", BRANCH / bench, BRANCH / host]
(project / "deps.edn").write_text("{:paths [" + " ".join(json.dumps(str(s)) for s in paths) + "]}")
cp = os.pathsep.join([str(upstream / bench), str(upstream / host), classpath_for(upstream, upstream, a.jvm_cp)])
if subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=upstream, text=True).strip() != "fc56446e29e0384e4ce5e373c29b6c524c263255":
    raise SystemExit("Expected original JVM fc56446e29e0384e4ce5e373c29b6c524c263255")
program, marker = {"input": ("freeze_rows", "TPC-C-WAREHOUSE-INPUT-OK"),
                   "handlers": ("handlers", "TPC-C-FIVE-HANDLERS-OK"),
                   "warehouse": ("warehouse", "TPC-C-WAREHOUSE-REOPEN-OK"),
                   "driver": ("driver", "TPC-C-DRIVER-OK")}[a.phase]
for label, cmd in (("jvm", [*java_command(cp, heap="4g", processors=4), "clojure.main"]),
                   ("jolt", [str(a.jolt.resolve()), "repl"])):
    if a.engine not in ("both", label):
        continue
    path = out / f"{label}-{a.phase}-db"
    if path.exists():
        raise SystemExit(f"Use a fresh destination for {path}")
    if a.phase == "driver" and not remote:
        shutil.copytree(out / f"{label}-warehouse-db", path)
    env = dict(os.environ, TPCC_STORE=str(path), TPCC_RESULT=str(out / f"{label}-{a.phase}.edn"),
               TPCC_ROWS=str(out / (f"{label}-rows" if a.phase == "input" or a.engine != "both" else "jvm-rows")),
               TPCC_WAREHOUSES=str(a.warehouses),
               TPCC_WAL="strict", TPCC_THREADS=str(a.threads), TPCC_TXNS=str(a.transactions),
               TPCC_WARMUP=str(a.warmup), TPCC_LOADER_SOURCE=str(upstream / bench / "datalevin_tpcc/datalevin.clj"))
    source = '(load-file ' + json.dumps(str(HERE / (program + ".clj"))) + ')\n(shutdown-agents)\n'
    proc = subprocess.run(cmd, input=source, text=True, cwd=project, env=env,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (out / f"{label}-{a.phase}.log").write_text(proc.stdout)
    if proc.returncode or marker not in proc.stdout:
        raise SystemExit(f"{label} failed; see {out}/{label}-{a.phase}.log")
if a.engine != "both":
    print("TPC-C-ENGINE-COMPLETE", a.engine, a.phase)
    sys.exit(0)
if a.phase == "input":
    def receipts(label):
        files = (out / f"{label}-rows").glob("*.ednl")
        return {f.name: hashlib.sha256(f.read_bytes()).hexdigest() for f in files}
    a1, a2 = receipts("jolt"), receipts("jvm")
    assert len(a1) == 9 and a1 == a2
    (out / "generator-sha256.json").write_text(json.dumps(a1, indent=2, sort_keys=True) + "\n")
elif a.phase in ("handlers", "warehouse"):
    code = '(require (quote clojure.edn)) (assert (apply = (map #(clojure.edn/read-string (slurp %)) *command-line-args*)))'
    # clojure.main exposes the remaining arguments to a script; use an explicit expression for -e.
    files = " ".join(json.dumps(str(out / f"{label}-{a.phase}.edn")) for label in ("jolt", "jvm"))
    subprocess.run([*java_command(cp, heap="256m"), "clojure.main", "-e", code.replace("*command-line-args*", "[" + files + "]")], check=True)
elif a.phase == "driver":
    files = " ".join(json.dumps(str(out / f"{label}-driver.edn")) for label in ("jolt", "jvm"))
    code = '(load-file ' + json.dumps(str(HERE / "check-driver.clj")) + ') (tpcc-driver-receipt/verify ' + files + ')'
    subprocess.run([*java_command(cp, heap="256m"), "clojure.main", "-e", code], check=True)
print("TPC-C-PARITY-OK", a.phase)
