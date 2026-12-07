#!/usr/bin/env python3
"""Measure one uncapped STATS-CEB import or three-pass query process on macOS."""
import argparse
import csv
import json
import os
from pathlib import Path
import platform
import re
import resource
import subprocess
import sys
import threading
import time


HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[2] / "full"))
from oracle import JAVA_OPENS, benchmark_project, classpath_for


def quoted(value):
    return json.dumps(str(value), ensure_ascii=False)


def prepare_queries(data, destination):
    rows = json.loads((data / "workload.json").read_text())
    if [r['id'] for r in rows] != list(range(1, 147)):
        raise ValueError("Expected all 146 original bindings")
    forms = [f"[{r['id']} {r['answer']} {r['query']}]" for r in rows]
    destination.write_text("[\n" + "\n".join(forms) + "\n]\n")


def invocation(args, sha, run):
    if args.engine == "jolt" and args.phase == "load":
        return ([sys.executable, str(benchmark_project(args.checkout) / "stats/import.py"),
                 str(args.data), str(args.database), "--converter", str(args.converter)], "", args.checkout)

    if args.engine == "jvm":
        command = ["java", "--enable-native-access=ALL-UNNAMED", *JAVA_OPENS, "-cp",
                   classpath_for(args.checkout, args.checkout, args.jvm_cp), "clojure.main"]
        cwd = args.checkout
    else:
        command = [str(args.jolt), "repl"]
        cwd = benchmark_project(args.checkout)

    forms = [f"(load-file {quoted(HERE / 'series.clj')})",
             f"(load-file {quoted(HERE / (args.engine + '.clj'))})"]
    if args.phase == "load":
        source = args.checkout / "benchmarks/stats-ceb/src/datalevin_stats_ceb/verify.clj"
        arguments = [source, args.data, args.database, sha]
        forms.append("(stats-jvm/load! " + " ".join(map(quoted, arguments)) + ")")
    else:
        queries = run / "queries.edn"
        prepare_queries(args.data, queries)
        arguments = [args.database, queries, run / "counts.csv", sha]
        forms.append(f"(stats-{args.engine}/run! " + " ".join(map(quoted, arguments)) + ")")
    if args.engine == "jolt":
        forms.append(":repl/quit")
    return command, "\n".join(forms) + "\n", cwd


def measure(command, forms, cwd, run):
    # Keep the monitor outside the engine's process group. RSS summed across the
    # group also observes the native converter launched by the Python importer.
    (run / "input.forms").write_text(forms)
    stop = threading.Event()
    errors = []
    samples = []
    env = dict(os.environ)
    if (run / 'queries.edn').exists():
        library = run / 'memory.dylib'
        subprocess.run(['cc', '-std=c11', '-O2', '-dynamiclib', str(HERE / 'memory.c'),
                        '-o', str(library)], check=True)
        env['STATS_RSS_LIBRARY'] = str(library)

    def sample(pgid, start):
        try:
            while not stop.is_set():
                output = subprocess.check_output(["ps", "-axo", "pgid=,pid=,rss="], text=True)
                children = [int(rss) * 1024 for group, pid, rss in map(str.split, output.splitlines())
                            if int(group) == pgid and int(pid) != pgid]
                if children:
                    samples.append((time.monotonic_ns() - start, len(children), sum(children)))
                stop.wait(0.1)
        except Exception as error:
            errors.append(error)

    with (run / "input.forms").open() as inputs, (run / "process.log").open('w') as log:
        start = time.monotonic_ns()
        with subprocess.Popen(["/usr/bin/time", "-l", "-o", str(run / "time.txt"), *command],
                              stdin=inputs, stdout=log, stderr=subprocess.STDOUT, cwd=cwd,
                              start_new_session=True, env=env) as process:
            thread = threading.Thread(target=sample, args=(process.pid, start))
            thread.start()
            try:
                status = process.wait()
                elapsed = time.monotonic_ns() - start
            finally:
                stop.set()
                thread.join()
    if errors:
        raise RuntimeError("Process-group RSS sampling failed") from errors[0]
    with (run / "rss.csv").open("w", newline="") as out:
        writer = csv.writer(out, lineterminator="\n")
        writer.writerow(["since_launch_ns", "processes", "tree_rss_bytes"])
        writer.writerows(samples)
    report = (run / "time.txt").read_text()
    counters = {name: int(value) for value, name in re.findall(r"^\s*(\d+)\s+([^\n]+)$", report, re.M)}
    return dict(exit_status=status, wall_seconds=elapsed / 1e9,
                peak_rss_bytes=counters["maximum resident set size"],
                peak_footprint_bytes=counters["peak memory footprint"],
                sampled_tree_peak_rss_bytes=max((s[2] for s in samples), default=None))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("engine", choices=["jolt", "jvm"])
    parser.add_argument("phase", choices=["load", "query"])
    parser.add_argument("--checkout", type=Path, required=True)
    parser.add_argument("--sha", required=True)
    parser.add_argument("--data", type=Path, required=True)
    parser.add_argument("--database", type=Path, required=True)
    parser.add_argument("--results", type=Path, required=True)
    parser.add_argument("--jvm-cp", type=Path)
    parser.add_argument("--jolt", type=Path)
    parser.add_argument("--converter", type=Path)
    args = parser.parse_args()
    for name in ("checkout", "data", "database", "results", "jvm_cp", "jolt", "converter"):
        value = getattr(args, name)
        if value is not None:
            setattr(args, name, value.resolve())
    if platform.system() != "Darwin":
        parser.error("This capture uses the macOS process memory counters")
    if args.engine == "jolt" and not (args.converter if args.phase == "load" else args.jolt):
        parser.error("Jolt import needs --converter and query needs --jolt")
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=args.checkout, text=True).strip()
    if sha != args.sha or subprocess.run(["git", "diff", "--quiet", "HEAD"], cwd=args.checkout).returncode:
        parser.error("Select a clean measured checkout and its complete commit SHA")
    if args.database.exists() != (args.phase == "query"):
        parser.error("Import into a fresh path and query an existing database")
    run = args.results / f"{args.engine}-{sha[:12]}-{args.phase}"
    run.mkdir(parents=True)
    command, forms, cwd = invocation(args, sha, run)
    metrics = measure(command, forms, cwd, run)
    metrics.update(engine=args.engine, sha=sha, phase=args.phase,
                   address_space_rlimit=list(resource.getrlimit(resource.RLIMIT_AS)),
                   rss_rlimit=list(resource.getrlimit(resource.RLIMIT_RSS)))
    if args.database.exists():
        metrics['store_bytes'] = sum(p.stat().st_size for p in args.database.rglob('*') if p.is_file())
    (run / "metrics.json").write_text(json.dumps(metrics, indent=2) + "\n")
    if metrics['exit_status']:
        raise SystemExit(f"Process failed: {run}")
    log = (run / 'process.log').read_text()
    if args.phase == 'query':
        valid = f"STATS-VERIFIED {sha} 438" in log
    else:
        tables = json.loads((args.data / 'tables.json').read_text())
        expected = sum(t['rows'] for t in tables.values())
        if args.engine == 'jvm':
            valid = f"STATS-IMPORTED {sha} {expected}" in log
        else:
            result = json.loads(log)
            header = (args.database / 'catalog.tsv').read_text().splitlines()[0].split('\t')
            valid = (result['rows'] == expected and int(header[1]) == result['facts']
                     and all(result['tables'][t]['rows'] == tables[t]['rows'] for t in tables))
    if not valid:
        raise SystemExit(f"Missing or inconsistent completion evidence: {run}")
    print(json.dumps(metrics), flush=True)


if __name__ == '__main__':
    main()
