"""Compare the archived C++ scan and the JIT and linked builds of one Jolt region."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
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


def build_cpp(repo, output, dlmdb):
    source = output / "cpp-source"
    component = "examples/jolt/full"
    names = subprocess.check_output(["git", "ls-tree", "--name-only", f"{CPP_COMMIT}:{component}"],
                                    cwd=repo, text=True).splitlines()
    build = "examples/jolt/parity/transactional-job/build.sh"
    files = [f"{component}/{n}" for n in names if n.endswith(".hpp") or n in ("import.cpp", "query.cpp")]
    for path in [build, *files]:
        dest = source / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(subprocess.check_output(["git", "show", f"{CPP_COMMIT}:{path}"], cwd=repo))
    out = output / "cpp-library"
    subprocess.run(["sh", source / build, out], check=True,
                   env=dict(os.environ, DATALEVIN_DLMDB_LIBRARY=str(dlmdb)))
    return out / ("libdtlv_transactional.dylib" if platform.system() == "Darwin" else "libdtlv_transactional.so")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("out", "repo", "jolt", "dlmdb", "jit", "linked", "store"):
        parser.add_argument("--" + arg, required=True, type=lambda value: Path(value).resolve())
    parser.add_argument("--cpp", type=lambda value: Path(value).resolve(),
                        help="Use the original measured library. Omit to build C++ from the pinned commit.")
    parser.add_argument("--region-commit", required=True)
    args = parser.parse_args()
    args.out.mkdir()
    fixed = args.repo / "benchmarks/JOB-bench/results/2026-12-07-job-fixed"
    src = args.repo / "benchmarks/jolt/full/native-reference-scan"
    original_binary = args.cpp is not None
    if not original_binary:
        args.cpp = build_cpp(args.repo, args.out, args.dlmdb)
    libraries = {name: getattr(args, name) for name in ("cpp", "jit", "linked")}
    workers = {}
    env = dict(os.environ, DTLV_BENCH_REGION_DIR=str(src))
    with tarfile.open(fixed / "captures.tar.gz") as archive:
        original = json.load(archive.extractfile("trial-1/result.json"))
        store_info = json.loads((fixed / "summary.json").read_text())["store"]
        if original_binary:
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

    def inventory():
        return {p.name: [p.stat().st_size, p.stat().st_mtime_ns]
                for p in (args.store / "jolt-ref-index").iterdir()}
    metadata = {
        "cpp_commit": CPP_COMMIT, "region_commit": args.region_commit,
        "runtime": subprocess.check_output([args.jolt, "--version"], text=True).strip(),
        "machine": subprocess.check_output(["uname", "-m"], text=True).strip(),
        "kernel_sha256": {mode: sha256(path) for mode, path in libraries.items()},
        "store": store_info, "orders": ORDERS,
    }

    def run(name, label):
        process = args.out / (label + "-" + name)
        commit = CPP_COMMIT if name == "cpp" else args.region_commit
        cmd = [sys.executable, workers[name], "jolt", "fresh", process, "--commit", commit,
               "--project", args.repo / "benchmarks/jolt", "--store", args.store, "--jolt", args.jolt,
               "--native", libraries[name], "--dlmdb", args.dlmdb]
        subprocess.run(cmd, env=env, check=True, timeout=300)
        log = (process / "console.log").read_text()
        if name == "jit":
            assert "[:installed-reference-scan :jit" in log, process
        assert "JOB-PASS-VERIFIED 113" in log and "error:" not in log.lower(), process

    # A copied store has its own index identity. Prepare its indexes through
    # the public C++ path before any timed run, then check reuse on both hosts.
    run("cpp", "warm")
    before = inventory()
    assert len(before) == 23, "Use a scratch store containing only data.mdb before its first run"
    metadata["index_bytes"] = sum(v[0] for v in before.values())
    (args.out / "protocol.json").write_text(json.dumps(metadata, indent=2) + "\n")
    for name in ("jit", "linked"):
        run(name, "warm")
        assert before == inventory(), name
    for number, order in enumerate(ORDERS, 1):
        for name in order:
            run(name, f"round-{number}")
    assert before == inventory()


if __name__ == "__main__":
    main()
