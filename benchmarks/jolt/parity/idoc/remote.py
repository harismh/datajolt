#!/usr/bin/env python3
"""Run full original IDoc client passes against a separate native Jolt server per case."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

here = Path(__file__).resolve().parent
sys.path.insert(0, str(here.parents[1] / "full"))
from oracle import benchmark_project, java_command

p = argparse.ArgumentParser(description=__doc__)
for key in ["source", "output"]:
    p.add_argument("--"+key, required=True, type=Path)
p.add_argument("--revision", required=True)
engine = p.add_mutually_exclusive_group(required=True)
engine.add_argument("--jolt", type=Path)
engine.add_argument("--jvm-cp", type=Path, help="Original upstream materialized classpath")
p.add_argument("--records", type=int, default=10000)
p.add_argument("--ops", type=int, default=10000)
p.add_argument("--warmup", type=int, default=1000)
p.add_argument("--threads", type=int, nargs="+", default=[1,4])
p.add_argument("--profiles", nargs="+", default=["strict","relaxed"], choices=["strict","relaxed"])
p.add_argument("--workloads", nargs="+", default=["A","C","F"], choices=["A","C","F"])
a = p.parse_args()
root = a.source.resolve()
out = a.output.resolve()
out.mkdir(exist_ok=True,parents=True)
if a.jolt:
    command = [str(a.jolt.resolve())]
else:
    if subprocess.check_output(["git","rev-parse","HEAD"],text=True,cwd=root).strip() != a.revision:
        p.error("Original JVM source revision differs from requested SHA")
    paths = [root/"benchmarks/idoc-bench/src", *[(root/x).resolve() for x in a.jvm_cp.read_text().strip().split(os.pathsep)]]
    command = [*java_command(os.pathsep.join(map(str,paths)),heap="2g",processors=4),"clojure.main"]
env = dict(os.environ, DATALEVIN_JOLT_REVISION=a.revision)
if len(a.revision) != 40:
    p.error("Expected a full native engine commit SHA")
def run_cell(cell, profile, count, workload):
    with tempfile.TemporaryDirectory(prefix="idoc-server-",dir=cell) as work:
        scratch = Path(work)
        auth = scratch/"auth.edn"
        auth.write_text('{"datalevin" {:password "idoc-test" :stores {:all {:prefix "idoc-bench-" :type :datalog :allow #{:read :write} :options {:wal? true :wal-durability-profile :'+profile+'}}}}}')
        log = cell/"server.log"
        with log.open("w") as serverlog:
            start = ([*command,"run","-m","datalevin.server",str(scratch/"db"),"0",str(auth)] if a.jolt
                     else [*command,str(here/"remote-server.clj"),str(scratch/"db"),profile])
            proc = subprocess.Popen(start,cwd=benchmark_project(root) if a.jolt else root,env=env,
                                    stdin=subprocess.PIPE,stdout=serverlog,stderr=subprocess.STDOUT)
            try:
                started = time.monotonic()
                while proc.poll() is None and time.monotonic()-started < 90:
                    port = re.search(r"(?:JOLT|JVM)-REMOTE 1 (\d+)",log.read_text())
                    if port:
                        break
                    time.sleep(.2)
                else:
                    raise RuntimeError(f"Native server startup failed: {log}")
                project=scratch/"client"
                project.mkdir()
                (project/"deps.edn").write_text("{:paths ["+" ".join(json.dumps(str(x)) for x in [root/"src",root/"benchmarks/idoc-bench/src"])+"]}")
                for role in ["warmup","measurement"]:
                    target=cell/(role+".edn")
                    if target.exists():
                        continue
                    runenv=dict(env,IDOC_RECORDS=str(a.records),IDOC_OPS=str(a.ops),IDOC_WARMUP=str(a.warmup),
                                IDOC_THREADS=str(count),IDOC_WORKLOAD=workload,IDOC_DURABILITY=profile,
                                IDOC_ROLE=role,IDOC_STORE=str(scratch/"unused"),IDOC_RESULT=str(target),
                                IDOC_JVM_REMOTE="false" if a.jolt else "true",
                                IDOC_REMOTE_URI="dtlv://datalevin:"+("idoc-test" if a.jolt else "datalevin")+"@127.0.0.1:"+port.group(1))
                    with (cell/(role+".log")).open("w") as stream:
                        result=subprocess.run([*command,"repl"] if a.jolt else command,input="(load-file "+json.dumps(str(here/"driver.clj"))+")\n(shutdown-agents)\n",
                                              text=True,cwd=project,env=runenv,stdout=stream,stderr=subprocess.STDOUT)
                    if result.returncode or not target.is_file():
                        raise RuntimeError(f"IDoc remote client failed: {cell}/{role}.log")
            finally:
                proc.stdin.close()
                if a.jolt:
                    proc.terminate()
                try:
                    proc.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
for profile in a.profiles:
    for count in a.threads:
        for workload in a.workloads:
            cell = out/f"{profile}-{count}-{workload}"
            cell.mkdir(exist_ok=True)
            if not (cell/"measurement.edn").is_file() or not (cell/"warmup.edn").is_file():
                run_cell(cell,profile,count,workload)
            print("IDOC-REMOTE-PAIR",cell.name,flush=True)
