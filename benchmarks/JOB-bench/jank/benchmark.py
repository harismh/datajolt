#!/usr/bin/env python3
"""Time Javelin on the transactional JOB snapshot and compare with archived Datalevin."""

import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import re
from statistics import median
import subprocess
import tarfile
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
CONTROL = HERE.parent / "results" / "2026-12-07-job-range-scans"
ARCHIVE = CONTROL / "captures.tar.gz"
SNAPSHOT = "c94f406b3eba212ad1da900b839ccb7f8ad980f336034dd7e13a9364716645b4"
QUERIES = "replay/replayed-queries.edn"
# Canonical EDNL answer encoding used by the replay archives. Discard its
# elapsed times. The Datalevin timings come from fc56446e_ms in the control.
REFERENCE = "replay/heldout/orders/reverse-b4480dfc-1/rows.ednl"
ROW = re.compile(r'^\{:query "(\d+[a-z])", :elapsed-ns (\d+), :rows (\[.*\])\}$')


def digest(file):
    with file.open("rb") as stream:
        result = hashlib.sha256()
        for block in iter(lambda: stream.read(2**20), b""):
            result.update(block)
        return result.hexdigest()


def observations(lines):
    values = {}
    for line in lines:
        match = ROW.fullmatch(line.strip())
        if not match:
            raise ValueError(f"Unexpected result line {line[:120]}")
        name, ns, rows = match.groups()
        if name in values or int(ns) <= 0:
            raise ValueError(f"Duplicate or invalid timing for {name}")
        values[name] = int(ns), rows
    if len(values) != 113:
        raise ValueError(f"Expected 113 results, found {len(values)}")
    return values


def inputs():
    with tarfile.open(ARCHIVE) as archive:
        return [archive.extractfile(entry).read() for entry in (QUERIES, REFERENCE)]


def verify_rows(measured, reference, order, label):
    if list(measured) != order:
        raise ValueError(f"{label} does not follow the captured query order")
    if {q: v[1] for q, v in measured.items()} != {q: v[1] for q, v in reference.items()}:
        raise ValueError(f"{label} contains an answer mismatch")


def verified_clocks(output, reference, order):
    clocks = []
    for path in sorted(output.glob("round-*.ednl")):
        measured = observations(path.read_text().splitlines())
        verify_rows(measured, reference, order, path)
        clocks.append({q: v[0] for q, v in measured.items()})
    if not clocks:
        raise ValueError("No measurements found")
    return clocks


def medians(clocks):
    return {q: median(sample[q] for sample in clocks) / 1e6 for q in clocks[0]}


def write_comparison(output, saved, before, after):
    """Rank remaining slowdowns by wall time, preserving gains and regressions."""
    baseline = medians(before)
    rows = []
    for row in saved:
        q = row["query"]
        datalevin = float(row["fc56446e_ms"])
        rows.append((q, baseline[q], after[q], baseline[q] - after[q], datalevin, after[q] - datalevin))
    with (output / "tuning.csv").open("w", newline="") as stream:
        writer = csv.writer(stream, lineterminator="\n")
        writer.writerow(["query", "initial_ms", "optimized_ms", "saved_ms", "datalevin_ms", "gap_to_datalevin_ms"])
        for q, *times in sorted(rows, key=lambda r: -r[-1]):
            writer.writerow([q, *(f"{t:.6f}" for t in times)])


def summarize(output, metadata):
    forms, oracle = inputs()
    order = re.findall(r"\[q-(\d+[a-z])\s+", forms.decode())
    reference = observations(oracle.decode().splitlines())
    clocks = verified_clocks(output, reference, order)
    times = medians(clocks)
    with (CONTROL / "per-query.csv").open(newline="") as stream:
        saved = list(csv.DictReader(stream))
    if len(saved) != 113 or set(row["query"] for row in saved) != set(reference):
        raise ValueError("The archive and four-engine control cover different queries")
    fields = ["query", "family", "jank_ms", "fc56446e_ms",
              "postgres_ms", "sqlite_lower_bound_ms", "sqlite_status"]
    with (output / "per-query.csv").open("w", newline="") as stream:
        writer = csv.DictWriter(stream, fields, extrasaction="ignore", lineterminator="\n")
        writer.writeheader()
        for row in saved:
            writer.writerow(dict(row, jank_ms=f"{times[row['query']]:.6f}"))
    seconds = [sum(sample.values()) / 1e9 for sample in clocks]
    saved_summary = json.loads((CONTROL / "summary.json").read_text())
    summary = {
        **metadata, "snapshot_sha256": SNAPSHOT, "revision": 21, "facts": 277878454,
        "queries": 113, "answers_verified": len(clocks) * 113,
        "jank_suite_seconds": seconds, "jank_median_seconds": median(seconds),
        "controls": CONTROL.name, "controls_sha256": digest(CONTROL / "per-query.csv"),
        "jvm_median_seconds": saved_summary["series"]["jvm"]["median_s"],
        "postgres_seconds": saved_summary["sql"]["postgres"]["retained"]["seconds"],
        "sqlite_lower_bound_seconds": saved_summary["sql"]["sqlite"]["retained"]["lower_bound_s"],
        "sqlite_timeouts": saved_summary["sql"]["sqlite"]["retained"]["timeouts"],
        "sqlite_differences": saved_summary["sql"]["sqlite"]["retained"]["differences"],
    }
    baseline = output / "baseline"
    if baseline.is_dir():
        before = verified_clocks(baseline, reference, order)
        write_comparison(output, saved, before, times)
        summary["baseline_median_seconds"] = median(sum(t.values()) / 1e9 for t in before)
        summary["baseline_answers_verified"] = len(before) * 113
    (output / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    print(json.dumps(summary, indent=2))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--store", type=Path)
    parser.add_argument("--runs", type=int, default=8)
    parser.add_argument("--prime", action="store_true", help="Run one verified, unreported pass first")
    parser.add_argument("--binary", type=Path, help="Ahead-of-time compiled job-bench executable")
    parser.add_argument("--summarize", action="store_true", help="Recheck existing raw rows offline")
    args = parser.parse_args()
    output = args.output.resolve()
    if args.summarize:
        return summarize(output, json.loads((output / "summary.json").read_text()))
    if not args.store or args.runs < 1:
        parser.error("Supply --store and a positive number of --runs")
    store = args.store.resolve()
    if digest(store / "data.mdb") != SNAPSHOT:
        raise ValueError("Unexpected benchmark snapshot SHA-256")
    output.mkdir(parents=True, exist_ok=False)
    queries, answers = inputs()
    version = subprocess.check_output([os.environ.get("JANK", "jank"), "print-binary-version"],
                                      text=True).strip()
    command = ([str(args.binary.resolve())] if args.binary else
               [str(ROOT / "script/jank"), "-O", "3", "--eager", "run-main", "job-bench", "--"])
    metadata = {"jank_binary_version": version, "compiler": "AOT -O 3" if args.binary else "eager JIT -O 3",
                "prime_passes": int(args.prime),
                "forms_sha256": hashlib.sha256(queries).hexdigest(),
                "reference_sha256": hashlib.sha256(answers).hexdigest()}
    with tempfile.TemporaryDirectory(prefix="javelin-job-") as work:
        forms, expected = Path(work) / "forms.edn", Path(work) / "answers.ednl"
        forms.write_bytes(queries)
        expected.write_bytes(answers)
        env = dict(os.environ, JANK_MODULE_PATH=str(HERE))
        snapshot = Path(work) / "snapshot"
        snapshot.mkdir()
        prepared = subprocess.check_output([*command, "--prepare", store, snapshot],
                                           text=True, cwd=ROOT, env=env)
        if prepared.strip():
            raise RuntimeError(f"Unexpected output preparing the JOB snapshot: {prepared[:500]}")
        metadata["prepared_sha256"] = digest(snapshot / "data.mdb")
        process = [*command, snapshot, forms, expected]
        if args.prime:
            primed = observations(subprocess.check_output(process, text=True, cwd=ROOT, env=env).splitlines())
            verify_rows(primed, observations(answers.decode().splitlines()),
                        re.findall(r"\[q-(\d+[a-z])\s+", queries.decode()), "Priming pass")
            print("Priming pass verified", flush=True)
        for i in range(1, args.runs + 1):
            path = output / f"round-{i:02d}.ednl"
            with path.open("x") as stream:
                subprocess.run(process, check=True, stdout=stream, cwd=ROOT, env=env)
            sample = observations(path.read_text().splitlines())
            print(f"Round {i}  {sum(t for t, _ in sample.values()) / 1e9:.6f} s", flush=True)
        if digest(snapshot / "data.mdb") != metadata["prepared_sha256"]:
            raise ValueError("The prepared snapshot changed during the experiment")
    if digest(store / "data.mdb") != SNAPSHOT:
        raise ValueError("The benchmark snapshot changed during the experiment")
    summarize(output, metadata)


if __name__ == "__main__":
    main()
