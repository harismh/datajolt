#!/usr/bin/env python3
"""Verify and time all STATS-CEB bindings in published order."""
import argparse
import csv
import hashlib
import json
import math
from pathlib import Path
import select
from statistics import median
import subprocess

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / "target/jank/stats-ceb"
DATALEVIN = Path(__file__).with_name("results") / "2026-12-12/datalevin/observations.csv"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def datalevin_baseline(expected):
    """Sum exactly the requested query IDs within each archived warm JVM pass."""
    passes = {i: {} for i in range(1, 9)}
    with DATALEVIN.open(newline="") as stream:
        for row in csv.DictReader(stream):
            run, q = int(row["run"]), int(row["id"])
            if row["series"] != "retained_plans" or not run or q not in expected:
                continue
            ns = int(row["elapsed_ns"])
            if (q in passes[run] or row["status"] != "ok" or ns <= 0
                    or int(row["expected_count"]) != expected[q] or int(row["actual_count"]) != expected[q]):
                raise ValueError(f"Invalid Datalevin reference for query {q}, pass {run}")
            passes[run][q] = ns
    if not expected or any(sample.keys() != expected.keys() for sample in passes.values()):
        raise ValueError("Incomplete Datalevin reference")
    return {"source": str(DATALEVIN.resolve().relative_to(ROOT)), "sha256": digest(DATALEVIN),
            "series": "retained_plans", "passes": len(passes), "queries": len(expected),
            "median_s": median(sum(sample.values()) for sample in passes.values()) / 1e9}


def expect(stream, *prefix):
    line = stream.readline().decode().split()
    if line[:len(prefix)] != list(prefix):
        raise RuntimeError(f"Expected {prefix}, received {line}")
    return line[len(prefix):]


def measure(binary, data, meta, seconds):
    """Restart after a timeout. Unbuffered reads keep the next line visible to select."""
    queries = meta["queries"]
    i = 0
    while i < len(queries):
        cmd = [str(binary), str(data), str(queries[i]["id"])]
        with subprocess.Popen(cmd, stdout=subprocess.PIPE, bufsize=0) as proc:
            try:
                expect(proc.stdout, "ready", str(meta["facts"]))
                while i < len(queries):
                    query = queries[i]
                    key = str(query["id"])
                    expect(proc.stdout, "start", key)
                    i += 1
                    if not select.select([proc.stdout], [], [], seconds)[0]:
                        proc.kill()
                        proc.wait()
                        print(f"Query {key} timed out at {seconds:g} s", flush=True)
                        yield query, None, None
                        break
                    actual, ns = map(int, expect(proc.stdout, "count", key))
                    if actual != query["expected_count"] or ns <= 0:
                        raise ValueError(f"Invalid result on query {key}: {actual} in {ns} ns")
                    # Account for the driver being descheduled after the start marker.
                    if ns > seconds * 1e9:
                        yield query, None, None
                    else:
                        yield query, actual, ns
                else:
                    if proc.stdout.read() or proc.wait() != 0:
                        raise RuntimeError("Unexpected end of benchmark")
            finally:
                if proc.poll() is None:
                    proc.kill()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--data", type=Path, default=BUILD)
    parser.add_argument("--binary", type=Path, default=BUILD / "stats-bench")
    parser.add_argument("--timeout", type=float, default=8, help="Seconds per query")
    parser.add_argument("--runs", type=int, default=1)
    parser.add_argument("--prime", action="store_true", help="Run one extra verified warm-up")
    parser.add_argument("--allow-timeouts", action="store_true",
                        help="Allow a partial baseline. Incorrect answers always fail.")
    args = parser.parse_args()
    if args.runs < 1 or not math.isfinite(args.timeout) or args.timeout <= 0:
        parser.error("Supply positive --runs and --timeout")
    meta = json.loads((args.data / "metadata.json").read_text())
    sources = json.loads(Path(__file__).with_name("sources.json").read_text())
    if meta["revision"] != sources["revision"] or any(
            meta["source_sha256"].get(k) != sha for k, sha in sources["sha256"].items()):
        raise ValueError("Prepared inputs differ from the pinned STATS-CEB source")
    if [q["id"] for q in meta["queries"]] != list(range(1, 147)):
        raise ValueError("Expected the complete 146-query workload in order")
    args.output.mkdir(parents=True, exist_ok=False)
    summary = {
        "revision": meta["revision"], "facts": meta["facts"],
        "rows": sum(t["rows"] for t in meta["tables"].values()),
        "queries": len(meta["queries"]), "templates": meta["template_count"],
        "forms_sha256": digest(args.data / "queries.edn"),
        "binary_sha256": digest(args.binary),
        "datalevin": datalevin_baseline({q["id"]: q["expected_count"] for q in meta["queries"]}),
        "timeout_s": args.timeout, "prime_passes": int(args.prime), "runs": [],
    }
    with (args.output / "per-query.csv").open("x", newline="") as stream:
        writer = csv.writer(stream, lineterminator="\n")
        writer.writerow(["run", "id", "template", "expected_count", "actual_count", "elapsed_ns", "status"])
        for run in range(0 if args.prime else 1, args.runs + 1):
            clocks = []
            for q, actual, ns in measure(args.binary.resolve(), args.data.resolve(), meta, args.timeout):
                status = "timeout" if ns is None else "ok"
                if ns is not None:
                    clocks.append(ns)
                if run:
                    writer.writerow([run, q["id"], q["template"], q["expected_count"], actual, ns, status])
                    stream.flush()
            missing = len(meta["queries"]) - len(clocks)
            capped = sum(clocks) / 1e9 + missing * args.timeout
            print(f"Pass {run}: {len(clocks)}/146 verified, {missing} timeouts, {capped:.6f} s capped", flush=True)
            if not run:
                if missing:
                    raise RuntimeError("Incomplete warm-up")
                continue
            summary["runs"].append({"run": run, "verified": len(clocks), "timeouts": missing,
                                    "capped_s": capped})
    summary["median_capped_s"] = median(r["capped_s"] for r in summary["runs"])
    (args.output / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    if not args.allow_timeouts and any(r["timeouts"] for r in summary["runs"]):
        raise SystemExit("Incomplete run. See per-query.csv for timed out queries.")
    if not any(r["timeouts"] for r in summary["runs"]):
        print(f"Median of {args.runs} passes: {summary['median_capped_s']:.6f} s, "
              f"archived Datalevin (warm JVM, reusable plans): {summary['datalevin']['median_s']:.6f} s")


if __name__ == "__main__":
    main()
