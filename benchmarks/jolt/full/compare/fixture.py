#!/usr/bin/env python3
"""Compare one reopened 165-datom fixture on JVM and three native Jolt read paths."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

FULL = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(FULL))
from oracle import classpath_for, java_command

PIN = "fc56446e29e0384e4ce5e373c29b6c524c263255"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="new EDN-lines file")
    parser.add_argument("--jvm-root", type=Path, required=True)
    parser.add_argument("--jvm-cp", type=Path)
    parser.add_argument("--native-build", type=Path, help="existing output from src/native/build")
    parser.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    args = parser.parse_args()
    upstream = args.jvm_root.resolve()
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=upstream, text=True).strip()
    if revision != PIN or args.output.exists():
        parser.error(f"Use JVM revision {PIN} and a fresh output file")
    java = java_command(classpath_for(upstream, upstream, args.jvm_cp), heap="700m", processors=2)
    example = FULL.parent
    benchmark = upstream / "benchmarks/JOB-bench/src/datalevin_bench/core.clj"
    with tempfile.TemporaryDirectory(prefix="jolt-scoped-job-") as stage:
        root = Path(stage)
        build = args.native_build.resolve() if args.native_build else root / "build"
        if not args.native_build:
            subprocess.run([FULL.parents[2] / "src/native/build", build], check=True)
        jvm = root / "jvm"
        jvm.mkdir()
        corpus, facts, schema = (root / name for name in ["corpus.edn", "facts.bin", "schema.tsv"])
        subprocess.run([*java, "clojure.main", "full/compare/fixture-jvm.clj", benchmark,
                        jvm, corpus, facts, schema], cwd=example, check=True, timeout=120)
        store = root / "columns"
        subprocess.run([build / "import", facts, schema, store], check=True)
        output = root / "rows.ednl"
        paths = [corpus, store, root / "jolt-tx", output]
        arglist = " ".join(json.dumps(str(p)) for p in paths)
        form = '(load-file "full/compare/fixture-jolt.clj")\n(fixture-comparison/compare! ' + arglist + ')\n'
        lib = build / ("libdtlv_columns.dylib" if sys.platform == "darwin" else "libdtlv_columns.so")
        proc = subprocess.run([args.jolt, "repl"], cwd=example, input=form, text=True,
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=120,
                              env={**os.environ, "DATALEVIN_JOLT_COLUMNS_LIBRARY": str(lib)})
        print(proc.stdout, end="")
        if proc.returncode or "FIXTURE-COMPARED 113 NONEMPTY 26" not in proc.stdout:
            raise SystemExit("Fixture comparison failed")
        with args.output.open("xb") as destination:
            destination.write(output.read_bytes())


if __name__ == "__main__":
    main()
