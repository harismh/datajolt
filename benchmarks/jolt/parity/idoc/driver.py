#!/usr/bin/env python3
"""Run the original Datalevin IDoc driver and check summaries in independently started processes."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[3]
sys.path.insert(0, str(REPO / "benchmarks/jolt/full"))
from oracle import java_command

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("--jvm-root", type=Path, required=True)
p.add_argument("--jvm-cp", type=Path, required=True, help="original IDoc JVM classpath")
p.add_argument("--jolt", type=Path, required=True)
p.add_argument("--output", type=Path, required=True)
p.add_argument("--jolt-revision", required=True)
p.add_argument("--records", type=int, default=10000)
p.add_argument("--operations", type=int, default=10000)
p.add_argument("--warmup", type=int, default=1000)
p.add_argument("--threads", nargs="+", type=int, required=True)
p.add_argument("--workloads", nargs="+", choices=["A","C","F"], default=["A","C","F"])
p.add_argument("--durabilities", nargs="+", choices=["strict","relaxed"], default=["strict","relaxed"])
a = p.parse_args()
root = a.jvm_root.resolve()
assert subprocess.check_output(["git", "rev-parse", "HEAD"], text=True, cwd=root).strip() == "fc56446e29e0384e4ce5e373c29b6c524c263255"
out = a.output.resolve()
out.mkdir(parents=True, exist_ok=True)
project = out / "project"
project.mkdir(exist_ok=True)
bench = Path("benchmarks/idoc-bench/src")
(project / "deps.edn").write_text("{:paths ["+" ".join(json.dumps(str(x)) for x in (REPO/"src", REPO/bench))+"]}")
cp = os.pathsep.join([str(root / bench), *[str((root / x).resolve()) for x in a.jvm_cp.read_text().strip().split(os.pathsep)]])
jvm = [*java_command(cp, heap="2g", processors=4), "clojure.main"]
for profile in a.durabilities:
    for count in a.threads:
        for workload in a.workloads:
            cell = out / f"{profile}-{count}-{workload}"
            cell.mkdir(exist_ok=True)
            receipts = []
            for label, cmd in (("jvm", jvm), ("jolt",[str(a.jolt.resolve()),"repl"])):
                for role in ("warmup","measurement"):
                    capture = cell / f"{label}-{role}.edn"
                    receipts.append(capture)
                    if capture.is_file():
                        continue
                    env = dict(os.environ, DATALEVIN_JOLT_REVISION=a.jolt_revision, IDOC_STORE=str(cell/f"{label}-{role}-db"),
                               IDOC_RESULT=str(capture), IDOC_ROLE=role, IDOC_DURABILITY=profile,
                               IDOC_THREADS=str(count), IDOC_WORKLOAD=workload, IDOC_RECORDS=str(a.records),
                               IDOC_WARMUP=str(a.warmup), IDOC_OPS=str(a.operations))
                    with (cell/f"{label}-{role}.log").open("w") as log:
                        c = subprocess.run(cmd, input="(load-file "+json.dumps(str(HERE/"driver.clj"))+")\n(shutdown-agents)\n",
                                           text=True,cwd=project,env=env,stdout=log,stderr=subprocess.STDOUT)
                    if c.returncode or not capture.is_file():
                        raise SystemExit(f"Missing successful capture for {capture}")
            subprocess.run([*jvm, HERE/"check_driver.clj", *receipts, cell/"checked.edn"], check=True)
            print("IDOC-ORIGINAL-CELL-OK", cell.name, flush=True)
