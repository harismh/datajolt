#!/usr/bin/env python3
"""Run a full original write-bench configuration and compare its two post-reopen samples."""
import argparse
import json
import os
import shutil
from pathlib import Path
import subprocess
import sys

here = Path(__file__).resolve().parent
repo = here.parents[3]
sys.path.insert(0, str(repo / "benchmarks/jolt/full"))
from oracle import JAVA_OPENS, classpath_for

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("--engine", choices=["jolt", "jvm", "compare"], required=True)
p.add_argument("--jvm-root", type=Path, required=True)
p.add_argument("--jvm-cp", type=Path, required=True)
p.add_argument("--jolt", type=Path, required=True)
p.add_argument("--jolt-source", type=Path, default=repo)
p.add_argument("--jolt-revision", required=True)
p.add_argument("--output", type=Path, required=True)
p.add_argument("--task", choices=[f"{api}-{mode}{suffix}" for api in ["dl","kv"]
                                 for mode in ["sync","async"] for suffix in ["","-wal"]], required=True)
p.add_argument("--batch", type=int, default=1000)
p.add_argument("--threads", type=int, default=1)
p.add_argument("--records", type=int, default=1000000)
p.add_argument("--mixed", type=int, default=0)
p.add_argument("--jvm-image", type=Path, help="Clone an original pure-write target and replay mixed against the copy")
p.add_argument("--jolt-image", type=Path, help="Clone a native pure-write target and replay mixed against the copy")
p.add_argument("--profile", choices=["strict","relaxed","extra"])
p.add_argument("--kv-policy", choices=["nometasync", "nosync", "writemap-mapasync"])
a = p.parse_args()
if a.kv_policy and (a.task != "kv-sync" or a.mixed):
    p.error("--kv-policy requires a pure kv-sync measurement")
up = a.jvm_root.resolve()
jvm_sha = subprocess.check_output(["git","rev-parse","HEAD"],cwd=up,text=True).strip()
if jvm_sha != "fc56446e29e0384e4ce5e373c29b6c524c263255":
    sys.exit("Expected original JVM fc56446e")
out = a.output.resolve()
out.mkdir(parents=True,exist_ok=True)
project = out / "project"
project.mkdir(exist_ok=True)
bench = Path("benchmarks/write-bench/src")
native = a.jolt_source.resolve()
(project / "deps.edn").write_text("{:paths ["+" ".join(json.dumps(str(x)) for x in [native/"src",native/bench])+"]}")
cp = str(up/bench)+os.pathsep+classpath_for(up, up, a.jvm_cp)
jvm = ["java", "--enable-native-access=ALL-UNNAMED", *JAVA_OPENS, "-cp", cp, "clojure.main"]
pairs = {engine:out / f"{engine}-{sha}" for engine,sha in [("jvm",jvm_sha),("jolt",a.jolt_revision)]}
if a.engine == "compare":
    expression = ('(require (quote clojure.edn)) (let [[a b] (map #(clojure.edn/read-string (slurp %)) ['+
                  ' '.join(json.dumps(str(d/"verified.edn")) for d in pairs.values())+
                  ']) keys [:pure :configuration :durability :after-write :mixed :after-mixed]] (assert (= (select-keys a keys) (select-keys b keys))) (println "WRITE-REOPENED-SAMPLES-MATCH" (count (:after-write a))))')
    subprocess.run([*jvm,"-e",expression],check=True)
else:
    d = pairs[a.engine]
    d.mkdir()
    rev = jvm_sha if a.engine == "jvm" else a.jolt_revision
    cmd = jvm if a.engine == "jvm" else [str(a.jolt.resolve()),"repl"]
    image = a.jvm_image if a.engine == "jvm" else a.jolt_image
    clone = None
    if image is not None:
        if not a.mixed or not (image / "data.mdb").is_file():
            sys.exit("A mixed replay requires a populated image and a positive operation count")
        clone = d / "initial-db"
        copy = ["cp","-cR"] if sys.platform == "darwin" else ["cp","-R","--reflink=auto"]
        subprocess.run([*copy,str(image.resolve()),str(clone)],check=True)
        shutil.copyfile(image.parent / "results.edn", d / "results.edn")
    phase = json.dumps(a.task)+" "+str(a.batch)+" "+str(a.threads)+" "+str(a.records)+" "+(":"+a.profile if a.profile else "nil")+" "+str(a.mixed)
    if clone is not None or a.kv_policy:
        phase += " " + (json.dumps(str(clone)) if clone is not None else "nil")
    if a.kv_policy:
        phase += " :" + a.kv_policy
    form = '(load-file '+json.dumps(str(here/"workload.clj"))+')\n(write-parity/run! '+json.dumps(str(d))+' '+phase+')\n(shutdown-agents)\n'
    env = dict(os.environ, WRITE_REVISION=rev, WRITE_ENGINE=a.engine, DATALEVIN_JOLT_REVISION=a.jolt_revision)
    with (d/"process.log").open("w") as log:
        timer = ["/usr/bin/time", "-l" if sys.platform == "darwin" else "-v"]
        proc = subprocess.run([*timer, *cmd], cwd=project, env=env, input=form, text=True,
                              stdout=log, stderr=subprocess.STDOUT)
    if proc.returncode or not (d/"verified.edn").is_file():
        sys.exit(f"Missing original result; inspect {d/'process.log'}")
