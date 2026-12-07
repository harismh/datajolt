#!/usr/bin/env python3
"""Run a commit-pinned pair of original SF1 benchmark processes with the typed JVM oracle."""
import argparse
import csv
import json
import os
from pathlib import Path
import subprocess
import sys
import time

here = Path(__file__).resolve().parent
sys.path.insert(0, str(here.parents[1] / "full"))
from oracle import benchmark_project

repo = here.parents[3]
p = argparse.ArgumentParser(description=__doc__)
p.add_argument("--jolt", type=Path, required=True)
p.add_argument("--jolt-root", type=Path, default=repo, help="Clean Jolt source checkout or extracted archive")
p.add_argument("--jolt-revision", required=True, help="Full SHA of that Jolt source")
p.add_argument("--store", type=Path, required=True, help="Closed native revision-18 SF1 database")
p.add_argument("--jvm-perf", type=Path, required=True, help="perf.csv from original JVM fc56446e's public LDBC CLI")
p.add_argument("--output", type=Path, required=True)
p.add_argument("--query", action="append", default=[], help="Select a query; default is all 21")
a = p.parse_args()
env = dict(os.environ, DATALEVIN_JOLT_REVISION=a.jolt_revision)
project = benchmark_project(a.jolt_root.resolve()) / "parity/ldbc"
out = a.output.resolve()
out.mkdir(parents=True,exist_ok=False)
if len(a.jolt_revision) != 40 or not (a.store / "data.mdb").is_file():
    p.error("Expected a 40-character Jolt revision and an existing native store")
def checks(path):
    with path.open() as src:
        return {r["Query"]: (r["Result SHA-256"], r["Result Count"], r["Status"]) for r in csv.DictReader(src)}
expected = checks(a.jvm_perf)
ids = set(a.query or expected)
if not ids.issubset(expected) or (not a.query and len(ids) != 21):
    p.error("Expected the complete original JVM oracle or explicitly selected query IDs")
for role in ["warmup","measurement"]:
    target = out/role
    target.mkdir()
    driver = "(load-file " + json.dumps(str(here/"full-cli.clj")) + ")\n"
    args = [json.dumps(str(a.store.resolve())),json.dumps(str(target)),":"+role,"["+" ".join(map(json.dumps,a.query))+"]"]
    driver += "(ldbc-full-parity/verify! "+" ".join(args)+")\n"
    with (target/"process.log").open("w") as log, (target/"replay.clj").open("w+") as commands:
        commands.write(driver)
        commands.seek(0)
        started = time.monotonic()
        with subprocess.Popen([str(a.jolt.resolve()), "repl"], cwd=project, stdin=commands,
                              env=env, stdout=log, stderr=subprocess.STDOUT) as process:
            _, status, usage = os.wait4(process.pid, 0)
            process.returncode = os.waitstatus_to_exitcode(status)
        elapsed = time.monotonic() - started
    rss_scale = 1 if sys.platform == "darwin" else 1024
    metrics = {"jolt": a.jolt_revision, "jvm": "fc56446e29e0384e4ce5e373c29b6c524c263255",
               "phase": role, "query_ids": sorted(ids), "wall_seconds": elapsed,
               "peak_rss_bytes": usage.ru_maxrss * rss_scale, "exit_code": process.returncode}
    (target/"process.json").write_text(json.dumps(metrics, indent=2) + "\n")
    if process.returncode or "LDBC-FULL-CLI-VERIFIED" not in (target/"process.log").read_text():
        raise SystemExit(f"Native verification failed in {target}")
    actual = checks(target/"perf.csv")
    if set(actual) != ids or any(actual[k] != expected[k] for k in ids):
        raise SystemExit(f"JVM digest, count or status mismatch in {target}")
print(f"{len(ids)} exact typed results and JVM digests in each of two processes")
