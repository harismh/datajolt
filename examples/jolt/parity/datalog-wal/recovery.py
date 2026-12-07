#!/usr/bin/env python3
"""Compare public Datalog results after real process deaths, then verify physical redo."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
PROJECT = HERE.parents[1]
sys.path.insert(0, str(HERE.parent / "kv"))
from wal_recovery import kill_at_boundary
sys.path.insert(0, str(PROJECT / "full"))
from oracle import classpath_for, java_command

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("--jolt", type=Path, required=True)
p.add_argument("--jvm-root", type=Path, required=True)
p.add_argument("--jvm-cp", type=Path, required=True)
p.add_argument("--output", type=Path, required=True)
a = p.parse_args()
root = Path(tempfile.mkdtemp(dir=a.output, prefix="datalog-wal-"))
u = a.jvm_root.resolve()
jvm = [*java_command(classpath_for(u, u, a.jvm_cp)), "clojure.main"]
jolt = [str(a.jolt.resolve())]
public = str(HERE / "public.clj")
cut = str(HERE / "cut.jolt")
def run(*args):
    subprocess.run(args, cwd=PROJECT, check=True, timeout=180)
for profile in ("strict", "relaxed", "extra"):
    for label, engine in (("jolt", jolt), ("jvm", jvm)):
        store = root / f"{profile}-{label}"
        marker = root / f"{profile}-{label}-ack"
        run(*engine, public, "seed", store, profile, marker)
        kill_at_boundary([*engine, public, "ack", store, profile, marker], marker)
        run(*engine, public, "read", store, profile, store.with_suffix(".edn"))
        run(*engine, public, "bulk", store, profile, store.with_suffix(".bulk"))
        assert store.with_suffix(".bulk").read_text() == "[4102 32 4099]"
        assert store.with_suffix(".edn").read_text() == f"[[[1 32] [2 64]] 2 [true true :{profile}]]"
store = root / "pending"
run(*jolt, public, "seed", store, "strict", root / "unused")
marker = root / "pre-commit"
kill_at_boundary([*jolt, cut, "flushed", store, marker], marker)
run(*jolt, cut, "raw", store, root / "raw.edn")
assert (root / "raw.edn").read_text() == '["{:x #{-1}}" nil]'
for attempt in range(2):
    out = root / f"recovered-{attempt}.edn"
    run(*jolt, public, "read", store, "strict", out)
    assert out.read_text() == (root / "strict-jvm.edn").read_text()
print("DATALOG-WAL-RECOVERY-OK", root)
