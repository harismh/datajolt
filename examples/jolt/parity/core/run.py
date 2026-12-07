#!/usr/bin/env python3
"""Read authoritative query forms on JVM, then run them with Jolt on separate stores."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
EXAMPLE = HERE.parents[1]
sys.path.insert(0, str(EXAMPLE / "full"))
from oracle import java_command, classpath_for

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--upstream", required=True, type=Path)
parser.add_argument("--jvm-cp", type=Path)
parser.add_argument("--jsqlparser", required=True, type=Path, help="original DSB dependency, JSQLParser 4.9")
parser.add_argument("--output", required=True, type=Path)
parser.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
args = parser.parse_args()
upstream = args.upstream.resolve()
rev = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=upstream, text=True).strip()
if rev != "fc56446e29e0384e4ce5e373c29b6c524c263255" or args.output.exists():
    parser.error("Use the pinned original JVM checkout and a fresh output filename.")
cp = os.pathsep.join([str(upstream / "benchmarks" / suite / "src") for suite in ["openrulebench", "math-bench", "tpch-bench", "tpcds-bench", "tpcc-bench"]]
                     + [str(upstream / "benchmarks/tpcds-bench/test"), str(args.jsqlparser.resolve()),
                        classpath_for(upstream, upstream, args.jvm_cp)])
with tempfile.TemporaryDirectory(prefix="jolt-other-parity-") as stage:
    env = {**os.environ, "PARITY_STAGE": stage, "PARITY_UPSTREAM": str(upstream)}
    for argv, forms, marker in [
        ([*java_command(cp, heap="1g", processors=2), "clojure.main"],
         '(load-file "parity/core/jvm.clj")\n', "JVM-ORACLE-PASSED"),
        ([args.jolt, "repl"], '(load-file "parity/core/jolt.clj")\n(audit!)\n', "JOLT-OBSERVED"),
    ]:
        child = subprocess.run(argv, input=forms, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                               cwd=EXAMPLE, env=env, timeout=180)
        print(child.stdout, end="")
        if child.returncode or marker not in child.stdout:
            raise SystemExit("Missing successful runtime marker")
    with args.output.open("xb") as target:
        target.write((Path(stage) / "observations.ednl").read_bytes())
