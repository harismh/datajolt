#!/usr/bin/env python3
"""Compare original generator records and retain worker-level SHA-256 and first divergence."""
import argparse
import hashlib
import itertools
import json
from pathlib import Path


def group(line):
    return " ".join(line.decode().split(" ", 5)[:5])[1:]


def digest(lines):
    workers = {}
    counts = {}
    for line in lines:
        key = group(line)
        workers.setdefault(key, hashlib.sha256()).update(line)
        counts[key] = counts.get(key, 0) + 1
    return {key: {"requests": counts[key], "sha256": state.hexdigest()}
            for key, state in sorted(workers.items())}


def compare(reference, candidate):
    # Group-level digests document worker-local order even under alternate interleavings.
    with reference.open("rb") as before, candidate.open("rb") as after:
        mismatches = 0
        first = None
        for index, (a, b) in enumerate(itertools.zip_longest(before, after), 1):
            if a != b:
                mismatches += 1
                if first is None:
                    first = {"line": index,
                             "jvm": a.decode().strip() if a else None,
                             "native": b.decode().strip() if b else None}
    with reference.open("rb") as before, candidate.open("rb") as after:
        ref = digest(before)
        native = digest(after)
    return {"mismatching_requests": mismatches, "first_divergence": first,
            "jvm_workers": ref, "native_workers": native}


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("jvm", type=Path)
    parser.add_argument("native", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--allow-differences", action="store_true")
    args = parser.parse_args()
    report = compare(args.jvm, args.native)
    args.output.write_text(json.dumps(report, indent=2) + "\n")
    print(sum(row["requests"] for row in report["native_workers"].values()),
          len(report["native_workers"]), report["mismatching_requests"], report["first_divergence"])
    if report["mismatching_requests"] and not args.allow_differences:
        raise SystemExit(1)
