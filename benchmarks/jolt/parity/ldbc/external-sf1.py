#!/usr/bin/env python3
"""Check original SF1 parameter selections against commit-pinned JVM perf receipts."""
import argparse
import csv
import json
import os
from pathlib import Path
import subprocess
import sys

here = Path(__file__).resolve().parent
sys.path.insert(0, str(here.parents[1] / "full"))
from oracle import benchmark_project

parser = argparse.ArgumentParser(description=__doc__)
for arg in ["jolt", "source", "db", "parameters", "output"]:
    parser.add_argument("--"+arg, type=Path, required=True)
parser.add_argument("--jvm-perf", type=Path, action="append", required=True)
parser.add_argument("--query", action="append")
parser.add_argument("--revision", required=True)
a = parser.parse_args()
if len(a.revision) != 40 or not (a.db / "data.mdb").is_file():
    parser.error("A full native git revision and existing SF1 database are required")
entries = {}
for path in a.jvm_perf:
    with path.open() as stream:
        for r in csv.DictReader(stream):
            if r["Status"] == "ok" and (not a.query or r["Query"] in a.query):
                key = (r["Query"],int(r["Parameter Index"]),int(r["Source Index"]))
                val = (int(r["Result Count"]), r["Result SHA-256"])
                if key in entries and entries[key] != val:
                    parser.error(f"Conflicting JVM observations at {key}")
                entries[key] = val
ids = sorted({k[0] for k in entries})
if not entries or (a.query and set(ids) != set(a.query)):
    parser.error("No successful JVM evidence for a selected query")
a.output.mkdir(parents=True,exist_ok=False)
out = a.output.resolve()
def edn(xs):
    return "["+" ".join(map(json.dumps,xs))+"]"
expected = "{"+", ".join(edn(k)+" "+edn(v) for k,v in entries.items())+"}"
(out/"expected.edn").write_text(expected)
args = [json.dumps(str(a.db.resolve())),json.dumps(str(a.parameters.resolve())),
        expected,json.dumps(str(out/"results.ednl")),"#{"+ " ".join(map(json.dumps,ids))+"}"]
forms = "(load-file "+json.dumps(str(here/"external-sf1.clj"))+")\n(ldbc-external-sf1/verify! "+" ".join(args)+")\n"
with (out/"process.log").open("w") as log:
    r = subprocess.run([str(a.jolt.resolve()),"repl"],input=forms,text=True,
                       cwd=benchmark_project(a.source.resolve()) / "parity/ldbc",
                       env=dict(os.environ,DATALEVIN_JOLT_REVISION=a.revision),stdout=log,stderr=subprocess.STDOUT)
if r.returncode or (out/"process.log").read_text().count("SF1-EXTERNAL-MATCH") != len(entries):
    raise SystemExit(f"SF1 replay incomplete; inspect {out}")
print(f"{len(entries)} original selections passed, including parameter and source indices")
