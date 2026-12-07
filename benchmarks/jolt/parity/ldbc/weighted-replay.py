#!/usr/bin/env python3
"""Replay original weighted queries on a closed native SF1 DLMDB store."""
import argparse
import json
import os
from pathlib import Path
import platform
import subprocess


def run():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jolt", required=True, type=Path)
    parser.add_argument("--store", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("cases", nargs="*", choices=("ic10", "ic14", "external"))
    options = parser.parse_args()
    if not os.environ.get("DATALEVIN_DLMDB_LIBRARY"):
        parser.error("set DATALEVIN_DLMDB_LIBRARY to the native library")
    work = Path(__file__).resolve().parent
    output = options.out.resolve()
    output.mkdir(parents=True, exist_ok=True)
    timer = ["/usr/bin/time", "-l" if platform.system() == "Darwin" else "-v"]
    command = [*timer, str(options.jolt.resolve()), "repl"]
    store = json.dumps(str(options.store.resolve()))
    for case in options.cases or ["ic10", "ic14", "external"]:
        log_path = output / f"weighted-{case}.log"
        raw_path = output / f"weighted-{case}.ednl"
        if raw_path.exists() or log_path.exists():
            parser.error(f"refusing to replace existing {case} capture")
        if case == "external":
            bindings = [str(options.store.resolve()), "weighted-ic14-external-jvm.edn", str(raw_path)]
            source = (
                f"(binding [*command-line-args* {json.dumps(bindings)}] "
                '(load-file "weighted-external.clj"))\n'
            )
            marker = "LDBC-SF1-EXTERNAL-WEIGHTED-OK"
        else:
            source = (
                '(load-file "sf1-reads.clj")\n'
                f"(ldbc-sf1-public/verify! {store} [:{case}] {json.dumps(str(raw_path))})\n"
            )
            marker = f"LDBC-SF1-ROWS-OK :{case}"
        with log_path.open("w") as log:
            process = subprocess.run(command, cwd=work, input=source, text=True, stdout=log,
                                     stderr=subprocess.STDOUT, check=False)
        log = log_path.read_text()
        if process.returncode or marker not in log or not raw_path.is_file():
            raise SystemExit(f"{case} failed. See {log_path}")
        print(next(line for line in log.splitlines() if marker in line), flush=True)


if __name__ == "__main__":
    run()
