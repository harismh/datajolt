#!/usr/bin/env python3
"""Extract upstream DataScript benchmark bodies and replay a single correctness invocation per case."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
EXAMPLE = HERE.parents[1]
sys.path.insert(0, str(EXAMPLE / "full"))
from oracle import classpath_for, java_command

READS = "q1 q2 q2-switch q3 q4 q5 qpred1 qpred2".split()
GRAPHS = "rules-wide-3x3 rules-wide-5x3 rules-wide-7x3 rules-wide-4x6 rules-long-10x3 rules-long-30x3 rules-long-30x5".split()
WRITES = "init add-1 add-5 add-all retract-5".split()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--upstream", type=Path, required=True)
    p.add_argument("--jvm-cp", type=Path, required=True)
    p.add_argument("--people", type=Path, required=True, help="EDN of frozen original core/people20k")
    p.add_argument("--output", type=Path, required=True, help="fresh output directory")
    p.add_argument("--engine", choices=["jolt", "jvm"], required=True)
    p.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    p.add_argument("--cases", choices=READS + GRAPHS + WRITES, nargs="+", default=READS + GRAPHS + WRITES)
    p.add_argument("--retract-order", type=Path, help="frozen original shuffle for retract-5")
    p.add_argument("--oracle", type=Path, help="optionally require byte-exact sorted JVM answers written by this runner")
    a = p.parse_args()
    up = a.upstream.resolve()
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=up, text=True).strip()
    if sha != "fc56446e29e0384e4ce5e373c29b6c524c263255":
        p.error("Use the pinned original JVM checkout.")
    a.output.mkdir()
    cp = classpath_for(up, up, a.jvm_cp)
    java = [*java_command(cp, "3g", 2), "clojure.main"]
    with tempfile.TemporaryDirectory(prefix="jolt-datascript-") as tmp:
        subprocess.run([*java, str(HERE / "extract.clj"),
                        str(up / "benchmarks/datascript-bench/src/datalevin_bench/datalevin.cljc"), tmp], check=True)
        for case in a.cases:
            answer = (a.output / (case + ".edn")).resolve()
            env = {**os.environ, "DS_PEOPLE": str(a.people.resolve()), "DS_PROBE": str(HERE / "capture.clj"),
                   "DS_ANSWER": str(answer)}
            if a.retract_order:
                env["DS_RETRACT_ORDER"] = str(a.retract_order.resolve())
            repl = [a.jolt, "repl"] if a.engine == "jolt" else java
            proc = subprocess.run(repl, input=f'(load-file "{Path(tmp) / (case + ".clj")}")\n', env=env,
                                  cwd=EXAMPLE if a.engine == "jolt" else up,
                                  text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            (a.output / (case + ".log")).write_text(proc.stdout)
            if proc.returncode or "DATASCRIPT-CASE-PASSED" not in proc.stdout or not answer.exists():
                raise SystemExit(f"{case} failed: {proc.stdout[-1200:]}")
            if a.oracle and (a.oracle / answer.name).read_bytes().rstrip(b"\n") != answer.read_bytes().rstrip(b"\n"):
                raise SystemExit(f"{case} returned different values from its original JVM oracle")
            print(case, "passed", flush=True)


if __name__ == "__main__":
    main()
