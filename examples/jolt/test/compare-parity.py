#!/usr/bin/env python3
"""Run the same public API parity case on Jolt and the JVM, then compare EDN."""

import argparse
import os
import subprocess
import tempfile
from pathlib import Path


MARKER = "PARITY-RESULT "


def result_from(proc):
    for line in proc.stdout.splitlines():
        if line.startswith(MARKER):
            return line[len(MARKER):]
    raise RuntimeError(f"No {MARKER.strip()} line in runtime output:\n{proc.stdout}")


def main():
    parser = argparse.ArgumentParser()
    repo = Path(__file__).resolve().parents[3]
    parser.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    parser.add_argument("--jvm-root", type=Path, default=repo,
                        help="JVM project with compiled target/classes (default: this checkout)")
    parser.add_argument("--jvm-cp", type=Path, help="optional output of clojure -Spath -M:dev")
    parser.add_argument("--case", type=Path, default=Path(__file__).with_name("parity.clj"))
    args = parser.parse_args()
    script = args.case.resolve()
    upstream = args.jvm_root.resolve()
    cp = (args.jvm_cp.read_text() if args.jvm_cp else subprocess.check_output(
        ["clojure", "-Spath", "-M:dev"], cwd=upstream, text=True))
    # The old parser.clj must be removed from *all* classpath roots so the JVM
    # actually selects this branch's shared parser.cljc.
    entries = [upstream / entry for entry in cp.strip().split(os.pathsep)]
    classpath = os.pathsep.join(map(str, [repo / "src",
        *(entry for entry in entries if entry.resolve() != (upstream/"src").resolve())]))
    java_options = [
        "--add-opens=java.base/" + module + "=ALL-UNNAMED"
        for module in ("java.lang", "java.nio", "java.util", "sun.nio.ch")
    ]

    with tempfile.TemporaryDirectory(prefix="datalevin-jolt-parity-") as root:
        jolt_dir = Path(root) / "jolt-db"
        jvm_dir = Path(root) / "jvm-db"
        jolt_dir.mkdir()
        jvm_dir.mkdir()
        jolt = subprocess.run(
            [args.jolt, "run", str(script), str(jolt_dir)],
            cwd=repo / "examples/jolt", text=True,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=90,
        )
        if jolt.returncode:
            raise RuntimeError(f"Jolt parity run failed:\n{jolt.stdout}")
        jvm = subprocess.run(
            ["java", "-Xmx700m", "-XX:ActiveProcessorCount=2", *java_options,
             "--enable-native-access=ALL-UNNAMED", "-cp", classpath,
             "clojure.main", str(script), str(jvm_dir)],
            cwd=repo / "examples/jolt", text=True,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=120,
        )
        if jvm.returncode:
            raise RuntimeError(f"JVM parity run failed:\n{jvm.stdout}")
        jolt_result = result_from(jolt)
        jvm_result = result_from(jvm)
        if jolt_result != jvm_result:
            raise SystemExit(
                "Parity mismatch\n"
                f"Jolt: {jolt_result}\n"
                f"JVM:  {jvm_result}\n"
            )
        print(f"PARITY-MATCH {jolt_result}")


if __name__ == "__main__":
    main()
