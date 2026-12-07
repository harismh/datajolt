#!/usr/bin/env python3
"""Verify the 146 original counts on a reopened Jolt snapshot."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
JVM_SHA = "fc56446e29e0384e4ce5e373c29b6c524c263255"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("prepared", type=Path, help="output of the pinned STATS prepare.py")
    parser.add_argument("snapshot", type=Path, help="snapshot created from the same prepared directory")
    parser.add_argument("--fixture", action="store_true", help="use the 24-row JVM fixture oracle")
    parser.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    args = parser.parse_args()
    bindings = json.loads((args.prepared / "workload.json").read_text())
    if [b["id"] for b in bindings] != list(range(1, 147)):
        parser.error("The input must contain the original 146 bindings in order.")
    git = ["git", "-C", str(ROOT)]
    paths = ["src/datalevin", "examples/jolt/full/*.cpp", "examples/jolt/full/*.hpp",
             "examples/jolt/full/build", "examples/jolt/stats/import.py"]
    rev = subprocess.check_output([*git, "log", "-1", "--format=%H", "--", *paths], text=True).strip()
    changes = subprocess.check_output([*git, "status", "--porcelain", "--", *paths], text=True)
    with tempfile.TemporaryDirectory(prefix="jolt-stats-query-") as tmp:
        manifest = Path(tmp) / "queries.edn"
        manifest.write_text("[\n" + "\n".join(
            f"[{b['id']} {b['query']} {int(b['answer'])}]" for b in bindings) + "\n]\n")
        env = {**os.environ, "STATS_QUERIES": str(manifest), "STATS_SNAPSHOT": str(args.snapshot.resolve()),
               "STATS_JOLT_SHA": f"WORKTREE_FROM_{rev}" if changes else rev, "STATS_JVM_SHA": JVM_SHA}
        env.pop("STATS_FIXTURE_ORACLE", None)
        if args.fixture:
            env["STATS_FIXTURE_ORACLE"] = str(HERE.parent / "parity/stats/jvm-relations.edn")
        child = subprocess.run([args.jolt, "repl"], cwd=HERE.parent, env=env, text=True,
                               input='(load-file "stats/check.clj")\n(check!)\n',
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=False)
        print(child.stdout, end="")
        if child.returncode or "STATS-COUNT-CHECK-PASSED" not in child.stdout:
            raise SystemExit("Count check failed.")


if __name__ == "__main__":
    main()
