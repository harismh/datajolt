"""Compare the archived C++ scan and the JIT and linked builds of one Jolt region."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile

CPP_COMMIT = "21f32f8d974f17fcc25e53ea55c1ea4c2512a564"
ORDERS = [
    ("cpp", "jit", "linked"), ("jit", "linked", "cpp"), ("linked", "cpp", "jit"),
    ("linked", "jit", "cpp"), ("jit", "cpp", "linked"), ("cpp", "linked", "jit"),
]


def sha256(path):
    with path.open("rb") as stream:
        digest = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            digest.update(chunk)
        return digest.hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("out", "repo", "jolt", "dlmdb", "cpp", "jit", "linked", "store"):
        parser.add_argument("--" + arg, required=True, type=lambda value: Path(value).resolve())
    parser.add_argument("--region-commit", required=True)
    args = parser.parse_args()
    args.out.mkdir()
    fixed = args.repo / "benchmarks/JOB-bench/results/2026-12-07-job-fixed"
    src = args.repo / "examples/jolt/full/native-reference-scan"
    libraries = {name: getattr(args, name) for name in ("cpp", "jit", "linked")}
    workers = {}
    env = dict(os.environ, DTLV_BENCH_REGION_DIR=str(src))
    with tarfile.open(fixed / "captures.tar.gz") as archive:
        original = json.load(archive.extractfile("trial-1/result.json"))
        store_info = json.loads((fixed / "summary.json").read_text())["store"]
        assert sha256(args.cpp) == original["kernel_sha256"]
        assert sha256(args.store / "data.mdb") == store_info["sha256"]
        for name in libraries:
            driver = args.out / ("driver-" + name)
            driver.mkdir()
            for filename in ("measure.py", "memory.py", "jolt-pass.clj", "replayed-queries.edn", "replayed-jvm.edn"):
                (driver / filename).write_bytes(archive.extractfile(filename).read())
            if name == "jit":
                # Setup is outside d/q. Process wall and memory include the JIT.
                main_file = driver / "jolt-pass.clj"
                init = '(load-file (str (System/getenv "DTLV_BENCH_REGION_DIR") "/%s"))\n'
                main_file.write_text((init % "scan.clj") + (init % "install.clj") +
                                     "(install-reference-scan/install!)\n" + main_file.read_text())
            workers[name] = driver / "measure.py"

    indexes = sorted((args.store / "jolt-ref-index").iterdir())
    def inventory():
        return {p.name: [p.stat().st_size, p.stat().st_mtime_ns] for p in indexes}
    before = inventory()
    assert len(before) == 23
    metadata = {
        "cpp_commit": CPP_COMMIT, "region_commit": args.region_commit,
        "runtime": subprocess.check_output([args.jolt, "--version"], text=True).strip(),
        "machine": subprocess.check_output(["uname", "-m"], text=True).strip(),
        "kernel_sha256": {mode: sha256(path) for mode, path in libraries.items()},
        "store": store_info, "orders": ORDERS, "index_bytes": sum(v[0] for v in before.values()),
    }
    (args.out / "protocol.json").write_text(json.dumps(metadata, indent=2) + "\n")

    def run(name, label):
        process = args.out / (label + "-" + name)
        commit = CPP_COMMIT if name == "cpp" else args.region_commit
        cmd = [sys.executable, workers[name], "jolt", "fresh", process, "--commit", commit,
               "--project", args.repo / "examples/jolt", "--store", args.store, "--jolt", args.jolt,
               "--native", libraries[name], "--dlmdb", args.dlmdb]
        subprocess.run(cmd, env=env, check=True, timeout=300)
        log = (process / "console.log").read_text()
        if name == "jit":
            assert "[:installed-reference-scan :jit" in log, process
        assert "JOB-PASS-VERIFIED 113" in log and "error:" not in log.lower(), process

    for name in ORDERS[0]:
        run(name, "warm")
    for number, order in enumerate(ORDERS, 1):
        for name in order:
            run(name, f"round-{number}")
    assert before == inventory() and set(indexes) == set((args.store / "jolt-ref-index").iterdir())


if __name__ == "__main__":
    main()
