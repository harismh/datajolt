#!/usr/bin/env python3
"""Capture the original pinned JVM IDoc schedule and assert every result in Jolt."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess


HERE = Path(__file__).resolve().parent
JOLT_PROJECT = HERE.parents[1]
PINNED = "fc56446e29e0384e4ce5e373c29b6c524c263255"
WORKLOADS = ("A", "C", "F")


def revision(root):
    return subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()


def digest(path):
    result = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jvm-root", required=True, type=Path)
    parser.add_argument("--jvm-cp", required=True, type=Path,
                        help="classpath including the original idoc-bench dependencies")
    parser.add_argument("--output", required=True, type=Path, help="fresh capture directory")
    parser.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    parser.add_argument("--records", default=10000, type=int)
    parser.add_argument("--warmup", default=1000, type=int)
    parser.add_argument("--ops", default=10000, type=int)
    parser.add_argument("--durability", choices=("off", "strict", "relaxed"), default="strict")
    parser.add_argument("--jolt-revision", default=os.environ.get("JOLT_REPLAY_REVISION"),
                        help="source commit for a git archive without repository metadata")
    args = parser.parse_args()
    root = args.jvm_root.resolve()
    if revision(root) != PINNED:
        parser.error(f"expected pinned JVM {PINNED}")
    if args.records < 1 or args.warmup < 1 or args.ops < 1:
        parser.error("records, warmup and ops must be positive")
    output = args.output.resolve()
    output.mkdir()
    classpath = [str((root / item).resolve()) for item in args.jvm_cp.read_text().strip().split(os.pathsep)]
    classpath.append(str(root / "benchmarks/idoc-bench/src"))
    subprocess.run(
        ["java", "-Xmx1400m", "-XX:ActiveProcessorCount=3", "--enable-native-access=ALL-UNNAMED",
         *[f"--add-opens=java.base/{pkg}=ALL-UNNAMED"
           for pkg in ("java.lang", "java.nio", "java.util", "sun.nio.ch")],
         "-cp", os.pathsep.join(classpath), "clojure.main", HERE / "trace-jvm.clj",
         output, str(args.records), str(args.warmup), str(args.ops),
         ",".join(WORKLOADS), ("relaxed-jvm" if args.durability == "relaxed" else "strict-jvm")],
        cwd=root, check=True,
    )
    for workload in WORKLOADS:
        subprocess.run(
            [args.jolt, "parity/idoc/trace-jolt.clj", output,
             output / f"jolt-db-{workload}", workload, args.durability],
            cwd=JOLT_PROJECT, check=True,
        )
        if not (output / f"{workload}-jolt.edn").is_file():
            raise SystemExit(f"missing successful Jolt capture for {workload}")
    files = sorted(output.glob("*.edn")) + sorted(output.glob("*.ednl"))
    summary = {"pinned_jvm_revision": PINNED, "jolt_durability": args.durability, "jolt_worktree_head": args.jolt_revision or revision(JOLT_PROJECT),
               "capture_sha256": {path.name: digest(path) for path in files}}
    (output / "manifest.json").write_text(json.dumps(summary, indent=2) + "\n")


if __name__ == "__main__":
    main()
