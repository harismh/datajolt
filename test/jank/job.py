#!/usr/bin/env python3
"""Generate the original JOB fixture oracle on the JVM and compare jank results."""

import argparse
import os
from pathlib import Path
import subprocess
import tempfile

TEST = Path(__file__).resolve().parent
REPO = TEST.parents[1]
REFERENCE = REPO / "test/reference/job"


def java_command(upstream, saved_cp):
    cp = (saved_cp.read_text() if saved_cp else subprocess.check_output(
        ["clojure", "-Spath", "-M:dev"], cwd=upstream, text=True))
    roots = [upstream / "benchmarks/JOB-bench/src", upstream / "src"]
    roots.extend(upstream / entry for entry in cp.strip().split(os.pathsep))
    opens = [f"--add-opens=java.base/{module}=ALL-UNNAMED"
             for module in ("java.lang", "java.nio", "java.util", "sun.nio.ch")]
    return ["java", "-Xmx700m", "-XX:ActiveProcessorCount=2",
            "--enable-native-access=ALL-UNNAMED", *opens, "-cp", os.pathsep.join(map(str, roots))]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jvm-root", type=Path, required=True,
                        help="JVM checkout with compiled target/classes and the JOB registry")
    parser.add_argument("--jvm-cp", type=Path,
                        help="saved output from clojure -Spath -M:dev in the JVM checkout")
    parser.add_argument("--corpus", type=Path,
                        help="fresh path at which to save the JVM oracle for subsequent checks")
    parser.add_argument("--oracle-only", action="store_true",
                        help="generate the corpus without running jank (requires --corpus)")
    args = parser.parse_args()
    if args.oracle_only and not args.corpus:
        parser.error("--oracle-only needs --corpus")
    if args.corpus and args.corpus.exists():
        parser.error("Use a fresh --corpus path")

    # The oracle reads this registry's original forms from the JVM checkout.
    upstream = args.jvm_root.resolve()
    command = java_command(upstream, args.jvm_cp)
    with tempfile.TemporaryDirectory(prefix="javelin-job-") as tmp:
        root = Path(tmp)
        corpus = args.corpus.resolve() if args.corpus else root / "corpus.edn"
        blank, nullable = root / "db", root / "nullable"
        blank.mkdir()
        nullable.mkdir()
        subprocess.run([*command, "clojure.main", "job-jvm.clj", str(corpus),
                        str(blank), str(nullable)], cwd=REFERENCE, check=True)
        if not args.oracle_only:
            env = dict(os.environ)
            paths = [str(TEST), env.get("JANK_MODULE_PATH")]
            env["JANK_MODULE_PATH"] = os.pathsep.join(filter(None, paths))
            subprocess.run([str(REPO / "script/jank"), "run", str(TEST / "job.jank"), "--", str(corpus)],
                           cwd=REPO, env=env, check=True)
            subprocess.run([str(REPO / "script/jank"), "run", str(TEST / "job_store.jank"), "--",
                            str(corpus), str(root / "jank")], cwd=REPO, env=env, check=True)


if __name__ == "__main__":
    main()
