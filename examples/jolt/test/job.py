#!/usr/bin/env python3
"""Compare upstream JOB parsed forms on the JVM and in a real Jolt REPL."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile

example = Path(__file__).resolve().parents[1]
repo = example.parents[1]
cli = argparse.ArgumentParser(description=__doc__)
cli.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
cli.add_argument("--jvm-root", type=Path, default=repo,
                 help="checkout containing compiled target/classes")
cli.add_argument("--jvm-cp", type=Path, help="saved output from clojure -Spath -M:dev")
args = cli.parse_args()
jvm_root = args.jvm_root.resolve()
cp = (args.jvm_cp.read_text() if args.jvm_cp else subprocess.check_output(
    ["clojure", "-Spath", "-M:dev"], cwd=jvm_root, text=True))
# Remove the other checkout's src; both hosts must load this parser.cljc.
roots = [jvm_root / item for item in cp.strip().split(os.pathsep)]
jvm_src = (jvm_root / "src").resolve()
branch_roots = [repo / "src", *(path for path in roots if path.resolve() != jvm_src)]
classpath = os.pathsep.join(map(str, branch_roots))
java = ["java", "-Xmx700m", "-XX:ActiveProcessorCount=2", "--enable-native-access=ALL-UNNAMED"]
java += [f"--add-opens=java.base/{module}=ALL-UNNAMED"
         for module in ["java.lang", "java.nio", "java.util", "sun.nio.ch"]]

with tempfile.TemporaryDirectory(prefix="datalevin-job-parser-") as tmp:
    root = Path(tmp)
    corpus = root / "corpus.edn"
    jvm_db, jolt_db = root / "jvm-db", root / "jolt-db"
    jvm_null_db, jolt_null_db = root / "jvm-null-db", root / "jolt-null-db"
    jvm_db.mkdir()
    jolt_db.mkdir()
    jvm_null_db.mkdir()
    jolt_null_db.mkdir()
    jvm_run = subprocess.run([*java, "-cp", classpath, "clojure.main", "test/job-jvm.clj",
                    str(corpus), str(jvm_db), str(jvm_null_db)], cwd=example, timeout=150)
    if jvm_run.returncode:
        raise SystemExit(jvm_run.returncode)
    quoted = [json.dumps(str(path), ensure_ascii=False) for path in (corpus, jolt_db, jolt_null_db)]
    form = '(load-file "test/job.clj")\n(job-probe/jolt-check ' + " ".join(quoted) + ")\n"
    result = subprocess.run([args.jolt, "repl"], input=form, cwd=example, text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=150)
    print(result.stdout, end="")
    # A REPL prints exceptions and continues with the next input.
    if result.returncode or "JOB-CHECK-PASSED 113" not in result.stdout:
        raise SystemExit("Jolt REPL probe did not finish")
