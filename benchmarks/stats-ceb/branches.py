#!/usr/bin/env python3
"""Verify the rotated prepared-count experiment and compute whole-query medians."""
import argparse
import csv
import json
from math import ceil
from pathlib import Path
from statistics import median

from benchmark import datalevin_baseline

# The 17 queries with a badges.Date upper bound, in published order.
IDS = (2, 6, 38, 41, 49, 55, 57, 58, 72, 79, 102, 107, 114, 125, 138, 143, 144)
# Three also specialize a second leaf (postLinks or votes).
SINGLE = tuple(i for i in IDS if i not in (41, 49, 125))
MODES = ("simd", "handwritten", "generated")


def check(path, modes, expected):
    with path.open(newline="") as stream:
        records = iter(csv.reader(stream))
        if next(records) != ["coverage", "45", "48", "1", "17"]:
            raise ValueError(f"{path}: unexpected query, branch, shape or case count")
        setup = {}
        for mode in modes[1:]:
            tag, name, ns = next(records)
            if (tag, name) != ("setup", mode) or int(ns) <= 0:
                raise ValueError(f"{path}: invalid setup for {mode}")
            setup[mode] = int(ns)
        batches = {mode: [] for mode in modes}
        for run in range(25):  # One verified warm-up and 24 balanced rotations.
            for pos in range(len(modes)):
                mode = modes[(pos + run) % len(modes)]
                times = {}
                for q in IDS:
                    tag, number, name, query, actual, ns = next(records)
                    if (tag, int(number), name, int(query)) != ("row", run, mode, q) or int(ns) <= 0:
                        raise ValueError(f"{path}: out-of-order or invalid observation at {run}/{mode}/{q}")
                    if int(actual) != expected.setdefault(q, int(actual)):
                        raise ValueError(f"{path}: inconsistent count for query {q}")
                    times[q] = int(ns)
                if run:
                    batches[mode].append(times)
        # Twenty leaf calls per batch. The single cold resolution is outside the timers.
        for mode in modes[1:]:
            if next(records) != ["cache", mode, "500", "1", "1", "1"]:
                raise ValueError(f"{path}: unexpected cache counters for {mode}")
        if next(records, None) is not None:
            raise ValueError(f"{path}: unexpected trailing observations")

    def totals(mode, ids):
        return [sum(batch[q] for q in ids) for batch in batches[mode]]

    results = {}
    simd = totals("simd", IDS)
    for mode in modes:
        samples = totals(mode, IDS)
        saved = [base - sample for base, sample in zip(simd, samples)]
        results[mode] = {
            "median_batch_ns": median(samples),
            "median_single_leaf_subset_ns": median(totals(mode, SINGLE)),
            "median_paired_saving_ns": median(saved),
            "faster_passes_vs_simd": sum(delta > 0 for delta in saved),
        }
    if "jit" in results:
        # Extrapolation only. A cold miss includes both codegen and cache insertion.
        saving = results["jit"]["median_paired_saving_ns"]
        results["jit"]["estimated_break_even_batches_vs_simd"] = (
            ceil(setup["jit"] / saving) if saving > 0 else None)
    return {"setup_ns": setup, "modes": results}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="Directory containing aot.csv and dynamic.csv")
    args = parser.parse_args()
    expected = {}
    aot = check(args.directory / "aot.csv", MODES, expected)
    dynamic = check(args.directory / "dynamic.csv", (*MODES, "jit"), expected)
    # Also check every count against all eight separately recorded JVM passes.
    print(json.dumps({"queries": IDS, "timed_passes": 24, "warmups": 1,
                      "datalevin": datalevin_baseline(expected),
                      "aot": aot, "dynamic": dynamic}, indent=2))


if __name__ == "__main__":
    main()
