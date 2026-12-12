#!/usr/bin/env python3
"""Run matched IMDb JOB passes or verify the saved answers, clocks and footprints."""

import argparse
import csv
import gzip
from hashlib import sha256
import json
import os
from pathlib import Path
import platform
import re
from statistics import median
import subprocess
import sys
import tarfile
import tempfile

import benchmark as job

ENGINES = ("javelin", "postgres")
SCHEDULES = ("consecutive", "alternating")
ROUNDS = 8
FOOTPRINT = "physical_footprint_bytes"
SQL_ANSWERS = "27137dbfbaa11d68a179f08fe7cba0c45fe423e1a13f3133b45ec96179ebfdbb"
REPLAY_FILES = {
    "pg186_common.py": "305db0e9a56cad0922f71970c618457d4bf99ad3570695708c430ff4c096e350",
    "memory.py": "77157dd42f368a5afb9e8f904251c7110dc156f91ce33dfa737533904328c7cc",
    "time-postgres.py": "7facc3d5467fc5d00f8a731c0b5b44314b7e2c7ceb609bb37096e9b2a0b2d539",
}


def passes(schedule):
    # Each engine's round zero primes its cache and is excluded from medians.
    if schedule == "consecutive":
        return [(n, engine) for engine in ENGINES for n in range(ROUNDS + 1)]
    if schedule == "alternating":
        return [(n, engine) for n in range(ROUNDS + 1)
                for engine in (ENGINES if n % 2 else reversed(ENGINES))]
    raise ValueError(f"Unexpected schedule {schedule}")


def references(sql_file):
    forms, expected = job.inputs()
    order = re.findall(r"\[q-(\d+[a-z])\s+", forms.decode())
    javelin = {q: rows for q, (_, rows) in job.observations(expected.decode().splitlines()).items()}
    if job.digest(sql_file) != SQL_ANSWERS:
        raise ValueError("Unexpected SQL answers")
    sql = json.loads(sql_file.read_text())
    if order != sorted(sql) or set(javelin) != set(sql):
        raise ValueError("Query sets or orders differ")
    return order, {"javelin": javelin, "postgres": sql}


def verify_pass(base, engine, order, expected):
    if engine == "javelin":
        values = job.observations(base.with_suffix(".ednl").read_text().splitlines())
        rows = {q: result for q, (_, result) in values.items()}
        times = {q: ns / 1e6 for q, (ns, _) in values.items()}
    else:
        with base.with_suffix(".csv").open(newline="") as stream:
            results = list(csv.DictReader(stream))
        if [r["query"] for r in results] != order:
            raise ValueError(f"Unexpected query order in {base}")
        rows = {r["query"]: json.loads(r["rows_json"]) for r in results}
        times = {r["query"]: float(r["elapsed_ms"]) for r in results}
    if list(times) != order or rows != expected or not all(0 < ms < float("inf") for ms in times.values()):
        raise ValueError(f"Invalid timing, order or answers in {base}")
    with gzip.open(base.with_suffix(".memory.csv.gz"), "rt") as stream:
        samples = list(csv.DictReader(stream))
    if len(samples) < 5 or any(int(s[FOOTPRINT]) <= 0 for s in samples):
        raise ValueError(f"Insufficient footprint data in {base}")
    if engine == "postgres" and max(int(s["process_count"]) for s in samples) < 2:
        raise ValueError(f"Incomplete PostgreSQL process coverage in {base}")
    return times, len(samples), max(int(s[FOOTPRINT]) for s in samples)


def measure(base, command, env, memory, server=None):
    # The same macOS sampler observes both clients. For SQL also walk the private
    # server's process tree, summing concurrent footprints before taking a peak.
    names = {"psql", "postgres"} if server else {"job-bench"}
    log = base.with_suffix(".log" if server else ".ednl")
    with log.open("x") as output, subprocess.Popen(command, stdout=output, env=env) as process:
        roots = [process.pid, server] if server else [process.pid]
        info = memory.record(base, roots, lambda: process.poll() is None, names)
        if process.wait():
            raise RuntimeError(f"Failed pass {base}")
    if {p["name"] for p in info["processes"].values()} != names:
        raise ValueError(f"Missing process in {base}")


def maintenance(pg):
    return pg.query("""SELECT sum(autovacuum_count), sum(autoanalyze_count),
        (SELECT count(*) FROM pg_stat_activity WHERE backend_type='autovacuum worker'
         AND datname=current_database())
        FROM pg_stat_user_tables WHERE schemaname='public'""")


def collect(raw, work, binary, store, schedule):
    # Reuse the archived loader's private socket, psql timer and sampler.
    if not (work / "settled").exists() or (work / "pgdata/postmaster.pid").exists():
        raise ValueError("Expected a prepared, stopped JOB test cluster")
    if job.digest(store / "data.mdb") != job.SNAPSHOT:
        raise ValueError("Unexpected IMDb snapshot")
    for name, digest in REPLAY_FILES.items():
        if job.digest(work / name) != digest:
            raise ValueError(f"Expected the original JOB replay file {name}")
    sys.path.insert(0, str(work))
    import memory
    import pg186_common as pg

    raw.mkdir(parents=True, exist_ok=False)
    forms, expected = job.inputs()
    (raw / "expected-sql.json").write_bytes((work / "inputs/expected-sql.json").read_bytes())
    order, answers = references(raw / "expected-sql.json")
    with tempfile.TemporaryDirectory(prefix="javelin-job-") as temp:
        temp = Path(temp)
        snapshot = temp / "snapshot"
        snapshot.mkdir()
        (temp / "queries.edn").write_bytes(forms)
        (temp / "answers.ednl").write_bytes(expected)
        subprocess.run([binary, "--prepare", store, snapshot], check=True)
        prepared = job.digest(snapshot / "data.mdb")
        cpu, cores, ram = subprocess.check_output(
            ["sysctl", "-n", "machdep.cpu.brand_string", "hw.ncpu", "hw.memsize"], text=True
        ).splitlines()
        meta = {
            "host": {"cpu": cpu, "cores": int(cores), "ram_bytes": int(ram), "macos": platform.mac_ver()[0]},
            "snapshot_sha256": job.SNAPSHOT, "prepared_sha256": prepared,
            "binary_sha256": job.digest(binary), "forms_sha256": sha256(forms).hexdigest(),
            "reference_sha256": sha256(expected).hexdigest(),
            "jank_binary_version": subprocess.check_output(
                [os.environ.get("JANK", "jank"), "print-binary-version"], text=True
            ).strip(),
            "replay_sha256": REPLAY_FILES,
            "interval_seconds": memory.INTERVAL,
            "database": json.loads((work / "database-checks.json").read_text()),
        }
        server = pg.start_server()
        try:
            meta["postgres"] = json.loads(pg.query("""SELECT json_build_object(
              'version', version(), 'collation', datcollate,
              'shared_buffers', current_setting('shared_buffers'), 'work_mem', current_setting('work_mem'),
              'parallel_per_gather', current_setting('max_parallel_workers_per_gather'),
              'jit_available', pg_jit_available(), 'autovacuum', current_setting('autovacuum'))
              FROM pg_database WHERE datname=current_database()"""))
            initial = maintenance(pg)
            if not initial.endswith("|0"):
                raise RuntimeError("Autovacuum in progress")
            for n, engine in passes(schedule):
                base = raw / f"{engine}-{n:02d}"
                print("Starting", base.name, flush=True)
                if engine == "javelin":
                    measure(base, [binary, snapshot, temp / "queries.edn", temp / "answers.ednl"],
                            dict(os.environ, JANK_MODULE_PATH=str(job.HERE)), memory)
                else:
                    measure(base, [sys.executable, work / "time-postgres.py", work / "inputs/queries",
                                   base.with_suffix(".csv")], pg.env, memory, server)
                times, count, peak = verify_pass(base, engine, order, answers[engine])
                if maintenance(pg) != initial:
                    raise RuntimeError(f"Maintenance overlapped {base}")
                print(f"Verified {len(times)} answers, {sum(times.values())/1000:.6f} s, "
                      f"{count} samples, {peak/2**20:.2f} MiB", flush=True)
        finally:
            pg.stop_server()
        if job.digest(snapshot / "data.mdb") != prepared or job.digest(store / "data.mdb") != job.SNAPSHOT:
            raise ValueError("Snapshot changed during measurement")
        (raw / "metadata.json").write_text(json.dumps(meta, indent=2) + "\n")


def report(raw, out):
    meta = json.loads((raw / "metadata.json").read_text())
    forms, expected = job.inputs()
    if (meta["snapshot_sha256"] != job.SNAPSHOT or meta["interval_seconds"] != 0.1
            or meta["replay_sha256"] != REPLAY_FILES or meta["forms_sha256"] != sha256(forms).hexdigest()
            or meta["reference_sha256"] != sha256(expected).hexdigest()):
        raise ValueError("Incorrect inputs or sampling protocol")
    order, answers = references(raw / "expected-sql.json")
    clocks = {k: [] for k in ENGINES}
    peaks = {k: [] for k in ENGINES}
    suite = {k: [] for k in ENGINES}
    runs = []
    for n, engine in passes(meta["schedule"]):
        times, count, peak = verify_pass(raw / f"{engine}-{n:02d}", engine, order, answers[engine])
        seconds = round(sum(times.values()) / 1000, 9)
        runs.append([n, engine, f"{seconds:.9f}", count, peak, f"{peak/2**20:.3f}"])
        if n:
            clocks[engine].append(times)
            peaks[engine].append(peak)
            suite[engine].append(seconds)

    mids = {k: {q: median(t[q] for t in clocks[k]) for q in order} for k in ENGINES}
    j, pg = (median(suite[k]) for k in ENGINES)
    mem = {k: median(peaks[k]) for k in ENGINES}
    controls = json.loads((job.CONTROL / "summary.json").read_text())
    sqlite = controls["sql"]["sqlite"]["retained"]
    mem["jolt"] = controls["series"]["combined"]["peak_bytes"][FOOTPRINT]
    mem["jvm"] = controls["series"]["jvm"]["peak_bytes"][FOOTPRINT]
    mem["sqlite"] = sqlite["peak"][FOOTPRINT]
    summary = {
        "measurement": meta, "controls": job.CONTROL.name, "queries": len(order),
        "warmups_per_engine": 1, "timed_passes_per_engine": ROUNDS,
        "verified_timed_answers_per_engine": ROUNDS * len(order),
        "jank_suite_seconds": suite["javelin"], "postgres_suite_seconds": suite["postgres"],
        "jank_median_seconds": j, "postgres_seconds": pg,
        "javelin_faster_queries": sum(mids["javelin"][q] < mids["postgres"][q] for q in order),
        "peak_footprint_bytes": mem, "time_reduction_pct": 100 * (1 - j / pg),
        "footprint_reduction_pct": 100 * (1 - mem["javelin"] / mem["postgres"]),
        "jolt_median_seconds": controls["series"]["combined"]["median_s"],
        "jvm_median_seconds": controls["series"]["jvm"]["median_s"],
        "sqlite_lower_bound_seconds": sqlite["lower_bound_s"],
        "sqlite_timeouts": sqlite["timeouts"], "sqlite_differences": sqlite["differences"],
    }
    with (job.CONTROL / "per-query.csv").open(newline="") as stream:
        saved = list(csv.DictReader(stream))
    if sorted(r["query"] for r in saved) != order:
        raise ValueError("Archived queries differ from the measured workload")
    out.mkdir(parents=True, exist_ok=False)
    with (out / "runs.csv").open("w", newline="") as stream:
        writer = csv.writer(stream, lineterminator="\n")
        writer.writerow(["round", "engine", "seconds", "samples", "peak_footprint_bytes", "peak_footprint_mib"])
        writer.writerows(runs)
    with (out / "per-query.csv").open("w", newline="") as stream:
        fields = ["query", "family", "jank_ms", "b4480dfc_ms", "fc56446e_ms",
                  "postgres_ms", "sqlite_lower_bound_ms", "sqlite_status"]
        writer = csv.DictWriter(stream, fields, extrasaction="ignore", lineterminator="\n")
        writer.writeheader()
        for row in saved:
            q = row["query"]
            writer.writerow(dict(row, jank_ms=f"{mids['javelin'][q]:.6f}", postgres_ms=f"{mids['postgres'][q]:.6f}"))
    (out / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    print(f"Verified {len(runs)} complete passes. Javelin median {j:.6f} s, PostgreSQL median {pg:.6f} s")


def publish(raw, out, schedule):
    # Preserve the actual order before clearing local archive timestamps.
    recorded = sorted(raw.glob("*.memory.csv.gz"), key=lambda p: p.stat().st_mtime_ns)
    if [p.name for p in recorded] != [f"{e}-{n:02d}.memory.csv.gz" for n, e in passes(schedule)]:
        raise ValueError("Observed process order differs from the requested schedule")
    metadata = raw / "metadata.json"
    meta = json.loads(metadata.read_text())
    meta["schedule"] = schedule
    metadata.write_text(json.dumps(meta, indent=2) + "\n")
    report(raw, out)
    with tarfile.open(out / "captures.tar.gz", "w:gz") as archive:
        for path in sorted(raw.iterdir()):
            if path.suffix in {".csv", ".ednl", ".gz"} or path.name in {"metadata.json", "expected-sql.json"}:
                header = archive.gettarinfo(str(path), arcname=path.name)
                header.uname = header.gname = ""
                header.uid = header.gid = header.mtime = 0
                with path.open("rb") as stream:
                    archive.addfile(header, stream)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path, help="New directory for summary and CSV files")
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--verify", type=Path, help="Recheck the published captures.tar.gz offline")
    group.add_argument("--pg-work", type=Path, help="Private PostgreSQL 18.6 replay directory")
    parser.add_argument("--schedule", choices=SCHEDULES, default="consecutive")
    parser.add_argument("--binary", type=Path)
    parser.add_argument("--store", type=Path)
    args = parser.parse_args()
    if args.out.exists():
        parser.error("Choose a new output directory")
    if args.verify:
        with tempfile.TemporaryDirectory() as temp, tarfile.open(args.verify) as archive:
            archive.extractall(temp, filter="data")
            report(Path(temp), args.out)
        return
    if not args.binary or not args.store:
        parser.error("Supply --binary and --store for a fresh run")
    work = args.pg_work.resolve()
    raw = work / f"passes-{args.schedule}"
    collect(raw, work, args.binary.resolve(), args.store.resolve(), args.schedule)
    publish(raw, args.out, args.schedule)


if __name__ == "__main__":
    main()
