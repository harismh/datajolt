#!/usr/bin/env python3
"""Verify the six capped JOB captures and write timings for every query."""
import argparse
import csv
import json
from pathlib import Path
import subprocess
import tempfile


HERE = Path(__file__).resolve().parent
PHASES = ("first", "retained_1", "retained_2", "mean")
ENGINES = ("baseline", "candidate", "jvm")
TIMING_COLUMNS = {
    "jolt": ("jolt_warm_ms", "jolt_1_ms", "jolt_2_ms", "jolt_retained_mean_ms"),
    "jvm": ("jvm_warm_ms", "jvm_397_ms", "jvm_396_ms", "jvm_retained_mean_ms"),
}


def join_pair(jolt, runs, engine, gib, oracle, destination):
    for name in (engine, "jvm"):
        run = runs / f"{name}-{gib}"
        metrics = json.loads((run / "metrics.json").read_text())
        if (metrics["limit_bytes"] != gib << 30 or metrics["swap_max_bytes"] != 0
                or metrics["swap_peak_bytes"] != 0 or metrics["events"]["oom_kill"]
                or metrics["exit_status"] or not metrics["guest_caches_dropped"]):
            raise ValueError(f"Incomplete or incorrectly limited benchmark: {run}")
    destination.mkdir()
    subprocess.run([
        jolt, "run", str(HERE.parent / "compare" / "join.clj"),
        str(runs / f"{engine}-{gib}" / "rows.ednl"), str(runs / f"jvm-{gib}" / "rows.ednl"),
        str(oracle), str(destination),
    ], cwd=HERE.parents[1], check=True, stdout=subprocess.DEVNULL)
    with (destination / "comparison.csv").open() as f:
        return {r["query"]: r for r in csv.DictReader(f)}


def timings(row, engine):
    return [row[key] for key in TIMING_COLUMNS[engine]]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jolt", required=True)
    parser.add_argument("--runs", type=Path, default=HERE / "runs")
    parser.add_argument("--oracle", type=Path, default=HERE.parent / "results/2026-12-06/jvm-rows.edn")
    parser.add_argument("--output", type=Path, default=HERE / "per-query.csv")
    args = parser.parse_args()
    columns = ["limit_gib", "query", "rows_edn"] + [
        f"{e}_{phase}_ms" for e in ENGINES for phase in PHASES]
    output = []
    table = {}
    with tempfile.TemporaryDirectory() as temporary:
        for gib in (2, 4):
            pairs = {}
            for engine in ("baseline", "candidate"):
                destination = Path(temporary) / f"{engine}-{gib}"
                pairs[engine] = join_pair(args.jolt, args.runs.resolve(), engine, gib, args.oracle.resolve(), destination)
            baseline = pairs["baseline"]
            candidate = pairs["candidate"]
            if len(baseline) != 113 or baseline.keys() != candidate.keys():
                raise ValueError(f"Expected 113 common queries at {gib} GiB")
            for q, base in baseline.items():
                new = candidate[q]
                jvm_times = timings(base, "jvm")
                if base["jvm_rows_edn"] != new["jvm_rows_edn"] or jvm_times != timings(new, "jvm"):
                    raise ValueError(f"Different JVM controls for {q} at {gib} GiB")
                # join.clj checked structural EDN equality against the oracle on all three passes.
                base_times = timings(base, "jolt")
                new_times = timings(new, "jolt")
                output.append([gib, q, base["jvm_rows_edn"], *base_times, *new_times, *jvm_times])
                means = (base_times[-1], new_times[-1], jvm_times[-1])
                table.setdefault(q, []).extend(f"{float(value):,.2f}" for value in means)
    with args.output.open("w", newline="") as f:
        writer = csv.writer(f, lineterminator="\n")
        writer.writerow(columns)
        writer.writerows(output)
    with args.output.with_name("all-queries.md").open("w") as f:
        f.write("# All 113 JOB queries under both memory limits\n\n")
        f.write("Times are the arithmetic means of two retained passes, in milliseconds. "
                f"The [CSV]({args.output.name}) includes returned values, the first pass and both individual repeats.\n\n")
        f.write("| Query | Baseline 2 GiB | Candidate 2 GiB | JVM 2 GiB | Baseline 4 GiB | Candidate 4 GiB | JVM 4 GiB |\n")
        f.write("|---|---:|---:|---:|---:|---:|---:|\n")
        for q, times in table.items():
            f.write("| " + " | ".join([q.removeprefix("q-"), *times]) + " |\n")
    print(f"Verified {len(output)} query/limit pairs across three engines and three passes.")


if __name__ == "__main__":
    main()
