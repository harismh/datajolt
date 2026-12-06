#!/usr/bin/env python3
"""Summarize separate PID resource samples and the client's wait4 timing."""
import csv
import json
from pathlib import Path
import re
import sys


def summarize(directory, prefix):
    directory = Path(directory)
    separator = "-" if prefix else ""
    with (directory / (prefix + separator + "resources.tsv")).open() as f:
        rows = list(csv.DictReader(f, delimiter="\t"))
    log = (directory / ((prefix or "native") + ".log")).read_text()
    result = {}
    for name in ("client", "server"):
        found = [row for row in rows if row[name + "_rss_kib"]]
        if not found:
            raise ValueError(f"Missing {name} samples")
        assert len({r[name + "_pid"] for r in found}) == 1
        first, last = found[0], found[-1]
        result[name] = {
            "pid": int(first[name + "_pid"]),
            "samples": len(found),
            "first_sample_seconds": float(first["elapsed_s"]),
            "last_sample_seconds": float(last["elapsed_s"]),
            "last_cpu_time": last[name + "_cpu"],
            "sampled_peak_rss_bytes": 1024 * max(int(row[name + "_rss_kib"]) for row in found),
        }
    result["client"]["wall_seconds"] = float(re.search(r"(\d+[.]\d+) real", log)[1])
    result["client"]["time_peak_rss_bytes"] = int(re.search(r"(\d+) +maximum resident set size", log)[1])
    return result


native, jvm, output = sys.argv[1:]
receipt = {"native": summarize(native, ""), "jvm": summarize(jvm, "jvm")}
Path(output).write_text(json.dumps(receipt, indent=2) + "\n")
print(json.dumps(receipt))
