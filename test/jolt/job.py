#!/usr/bin/env python3
"""Compare upstream JOB parsed forms on the JVM and in a real Jolt REPL."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

project = Path(__file__).resolve().parent
repo = project.parents[1]
sys.path.insert(0, str(repo / "benchmarks/jolt/full"))
from oracle import java_command, job_classpath

cli = argparse.ArgumentParser(description=__doc__)
cli.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
cli.add_argument("--jvm-root", type=Path, default=repo,
                 help="checkout containing compiled target/classes")
cli.add_argument("--jvm-cp", type=Path, help="saved output from clojure -Spath -M:dev")
args = cli.parse_args()
jvm_root = args.jvm_root.resolve()
java = java_command(job_classpath(jvm_root, repo, args.jvm_cp), heap="700m", processors=2)

with tempfile.TemporaryDirectory(prefix="datalevin-job-parser-") as tmp:
    root = Path(tmp)
    corpus = root / "corpus.edn"
    jvm_db, jolt_db = root / "jvm-db", root / "jolt-db"
    jvm_null_db, jolt_null_db = root / "jvm-null-db", root / "jolt-null-db"
    jvm_db.mkdir()
    jolt_db.mkdir()
    jvm_null_db.mkdir()
    jolt_null_db.mkdir()
    jvm_run = subprocess.run([*java, "clojure.main", "job-jvm.clj",
                    str(corpus), str(jvm_db), str(jvm_null_db)], cwd=project, timeout=150)
    if jvm_run.returncode:
        raise SystemExit(jvm_run.returncode)
    quoted = [json.dumps(str(path), ensure_ascii=False) for path in (corpus, jolt_db, jolt_null_db)]
    form = '(load-file "job.clj")\n(job-probe/jolt-check ' + " ".join(quoted) + ")\n"
    result = subprocess.run([args.jolt, "repl"], input=form, cwd=project, text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=150)
    print(result.stdout, end="")
    # A REPL prints exceptions and continues with the next input.
    if result.returncode or "JOB-CHECK-PASSED 113" not in result.stdout:
        raise SystemExit("Jolt REPL probe did not finish")
