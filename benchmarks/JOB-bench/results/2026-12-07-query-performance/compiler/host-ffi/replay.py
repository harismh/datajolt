"""Measure fresh host processes serially and check the returned C strings."""
import csv
import hashlib
import json
import os
from pathlib import Path
import re
import statistics
import subprocess
import sys

HERE = Path(__file__).resolve().parent
ORDER = ("jolt", "jdk", "jdk", "jolt")
PASSES = ("warm", "pass1", "pass2")
ROW = re.compile(r"^\[(q-\w+) (\d+) (\d+) (.+)\]$")


def collect(directory):
    with ((directory / "per-query.csv").open("w", newline="") as output,
          (directory / "per-pass.csv").open("w", newline="") as totals):
        writer = csv.writer(output, lineterminator="\n")
        summary = csv.writer(totals, lineterminator="\n")
        summary.writerow(("run", "host", "phase", "elapsed_ns", "cpp_ns",
                          "outside_cpp_ns", "median_query_outside_cpp_ns"))
        writer.writerow(("run", "host", "phase", "query", "elapsed_ns",
                         "cpp_ns", "reply"))
        baseline = None
        for i, host in enumerate(ORDER, 1):
            for phase in PASSES:
                replies = []
                elapsed_times, native_times, differences = [], [], []
                path = directory / f"{i}-{host}" / f"{phase}.ednl"
                for line in path.read_text(encoding="utf-8").split("\n")[:-1]:
                    query, elapsed, native, reply = ROW.fullmatch(line).groups()
                    reply = json.loads(reply)
                    elapsed, native = int(elapsed), int(native)
                    elapsed_times.append(elapsed)
                    native_times.append(native)
                    differences.append(elapsed - native)
                    replies.append((query, reply))
                    writer.writerow((i, host, phase, query[2:], elapsed, native, reply))
                summary.writerow((i, host, phase, sum(elapsed_times), sum(native_times),
                                  sum(differences), statistics.median(differences)))
                assert len(replies) == len({query for query, _ in replies}) == 113, path
                if baseline is None:
                    baseline = replies
                assert replies == baseline, path
    encoded = json.dumps(baseline, ensure_ascii=False, separators=(",", ":")).encode()
    print("Identical query order and returned strings across 12 passes:",
          hashlib.sha256(encoded).hexdigest())


def replay(directory):
    directory.mkdir(parents=True, exist_ok=True)
    for i, host in enumerate(ORDER, 1):
        run_dir = directory / f"{i}-{host}"
        run_dir.mkdir()
        print(f"Starting control run {i}: {host}", flush=True)
        with (run_dir / "process.log").open("w") as log:
            subprocess.run([HERE / "run", host], env={**os.environ, "JOB_OUTPUT": str(run_dir)},
                           stdout=log, stderr=subprocess.STDOUT, check=True)
    collect(directory)


if __name__ == "__main__":
    replay(Path(sys.argv[1]).resolve())
