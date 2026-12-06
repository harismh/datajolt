#!/usr/bin/env python3
"""Run the upstream JVM capture inside a real clojure.main REPL."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import tempfile

REVISION = "fc56446e29e0384e4ce5e373c29b6c524c263255"
HERE = Path(__file__).resolve().parent
CAPTURE = HERE / "jvm-capture.clj"
PROVENANCE = HERE / "jvm-provenance.clj"
PROBE = HERE / "jvm-probe.clj"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--upstream", type=Path, required=True,
                        help="materialized original Datalevin checkout")
    parser.add_argument("--jvm-cp", type=Path,
                        help="explicit pinned JOB .cpcache classpath file")
    parser.add_argument("--database", type=Path,
                        help="already-populated upstream JOB DLMDB directory")
    parser.add_argument("--output", type=Path, default=HERE / "jvm-rows.ednl")
    parser.add_argument("--verify-query-vector", type=Path,
                        help="compare ordered job/queries forms to this EDN corpus; no DB access")
    parser.add_argument("--probe", action="store_true",
                        help="run separate q-1a/q-2c live REPL assertions; no timed series")
    parser.add_argument("--log", type=Path)
    parser.add_argument("--timeout", type=int, default=1800)
    args = parser.parse_args()
    if args.probe and args.verify_query_vector:
        raise SystemExit("Choose either --probe or --verify-query-vector")

    upstream = args.upstream.resolve()
    job = upstream / "benchmarks/JOB-bench"
    cp_files = sorted((job / ".cpcache").glob("*.cp"))
    if args.jvm_cp:
        cp_file = args.jvm_cp.resolve()
    elif len(cp_files) == 1:
        cp_file = cp_files[0]
    else:
        raise SystemExit(f"Use --jvm-cp to select one pinned JOB classpath file; found {cp_files}")
    if not cp_file.is_file():
        raise SystemExit(f"Missing JVM classpath file: {cp_file}")
    opts_file = cp_file.with_suffix(".jvm")
    if not opts_file.is_file():
        raise SystemExit(f"Missing JVM options file: {opts_file}")
    revision = subprocess.check_output(
        ["git", "rev-parse", "HEAD"], cwd=upstream, text=True
    ).strip()
    if revision != REVISION:
        raise SystemExit(f"Expected upstream {REVISION}, found {revision}")
    if not args.verify_query_vector and not args.probe:
        if not args.database or not args.database.is_dir():
            raise SystemExit("A populated --database is required for timed capture")
        if args.output.exists():
            raise SystemExit(f"Refusing to overwrite existing capture: {args.output}")
    if args.verify_query_vector and not args.verify_query_vector.is_file():
        raise SystemExit(f"Missing query corpus: {args.verify_query_vector}")

    classpath = []
    for entry in cp_file.read_text().strip().split(os.pathsep):
        path = Path(entry)
        classpath.append(str((job / path).resolve() if not path.is_absolute() else path))
    opts = opts_file.read_text().splitlines()
    command = ["java", "-Xmx6g", *opts, "-cp", os.pathsep.join(classpath), "clojure.main"]
    env = os.environ.copy()
    if args.probe:
        if not args.database or not args.database.is_dir():
            raise SystemExit("A populated --database is required for the live query probe")
        script = PROBE
        env.update({
            "JVM_CAPTURE_DB": str(args.database.resolve()),
            "JVM_CAPTURE_TEST": str(job / "test/datalevin_bench/core_test.clj"),
        })
        sentinel = "JVM-PROBE-PASSED"
    elif args.verify_query_vector:
        script = PROVENANCE
        env["JVM_CAPTURE_CORPUS"] = str(args.verify_query_vector.resolve())
        sentinel = "JVM-PROVENANCE-PASSED 113 ordered query forms equal"
    else:
        script = CAPTURE
        env.update({
            "JVM_CAPTURE_DB": str(args.database.resolve()),
            "JVM_CAPTURE_TEST": str(job / "test/datalevin_bench/core_test.clj"),
            "JVM_CAPTURE_OUTPUT": str(args.output.resolve()),
        })
        sentinel = "JVM-CAPTURE-PASSED 339"
    load_form = f'(load-file "{script}")\n'
    log_path = args.log or (Path(tempfile.gettempdir()) / f"jolt-jvm-repl-{os.getpid()}.log")
    with log_path.open("x") as log:
        process = subprocess.run(
            command, input=load_form, text=True, cwd=job, env=env,
            stdout=log, stderr=subprocess.STDOUT, timeout=args.timeout,
        )
    if process.returncode:
        raise SystemExit(f"JVM REPL failed ({process.returncode}); see {log_path}")
    output = log_path.read_text()
    if sentinel not in output:
        raise SystemExit(f"Expected success marker missing; see {log_path}")
    if args.probe:
        print(f"Representative live d/q probe passed; REPL log: {log_path}")
    elif args.verify_query_vector:
        print(f"Ordered query vector matches corpus; REPL log: {log_path}")
    else:
        lines = args.output.read_text().splitlines()
        if len(lines) != 340:
            raise SystemExit(f"Expected metadata + 339 query rows, found {len(lines)} lines")
        phases = {"warm": [], "retained-1": [], "retained-2": []}
        pattern = re.compile(r'^\{:phase :(warm|retained-1|retained-2), :seed \d+, :query "([^"]+)", :elapsed-ns \d+, :rows ')
        for line in lines[1:]:
            match = pattern.match(line)
            if not match:
                raise SystemExit("Malformed EDN query row")
            phases[match.group(1)].append(match.group(2))
        for phase, ids in phases.items():
            if len(ids) != 113 or len(set(ids)) != 113:
                raise SystemExit(f"Expected 113 distinct query IDs for {phase}, got {len(ids)}")
        print(f"Captured 339 checked d/q results to {args.output}; REPL log: {log_path}")


if __name__ == "__main__":
    main()
