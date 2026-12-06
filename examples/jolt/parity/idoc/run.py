#!/usr/bin/env python3
"""Replay the bounded Jolt and pinned-JVM IDoc checks on fresh stores."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
PROJECT = HERE.parents[1]


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--jvm-root", type=Path, required=True,
                   help="pinned fc56446e JVM checkout")
    p.add_argument("--jvm-cp", type=Path, required=True,
                   help="classpath file, with entries relative to --jvm-root")
    p.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    args = p.parse_args()
    root = args.jvm_root.resolve()
    if subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip() != "fc56446e29e0384e4ce5e373c29b6c524c263255":
        p.error("Use the original pinned JVM checkout.")
    entries = args.jvm_cp.read_text().strip().split(os.pathsep)
    cp = os.pathsep.join(str((root / x).resolve()) if not Path(x).is_absolute() else x
                         for x in entries)
    with tempfile.TemporaryDirectory(prefix="idoc-parity-") as tmp:
        tmp = Path(tmp)
        env = os.environ.copy()
        env["IDOC_PARITY_FIXTURE"] = str(HERE / "fixture.edn")
        subprocess.run([args.jolt, "parity/idoc/jolt.clj", str(tmp / "jolt-index")],
                       cwd=PROJECT, env=env, check=True)
        subprocess.run([args.jolt, "parity/idoc/jvm.clj", str(tmp / "jolt-common")],
                       cwd=PROJECT, env=env, check=True)
        java = ["java", "-Xmx700m", "-XX:ActiveProcessorCount=2",
                "--add-opens=java.base/java.lang=ALL-UNNAMED",
                "--add-opens=java.base/java.nio=ALL-UNNAMED",
                "--add-opens=java.base/java.util=ALL-UNNAMED",
                "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
                "--enable-native-access=ALL-UNNAMED", "-cp", cp,
                "clojure.main", str(HERE / "jvm.clj"), str(tmp / "jvm")]
        subprocess.run(java, cwd=root, env=env, check=True)


if __name__ == "__main__":
    main()
