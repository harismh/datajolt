"""Kill the writer at known commit boundaries and compare fresh-process KV reads."""
import argparse
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile
import time


HERE = Path(__file__).resolve().parent
PROJECT = HERE.parent.parent
sys.path.insert(0, str(PROJECT / "full"))
from oracle import JAVA_OPENS, classpath_for


def kill_at_boundary(command, marker):
    with subprocess.Popen(command, cwd=PROJECT) as child:
        try:
            deadline = time.monotonic() + 120
            while not marker.is_file():
                if child.poll() is not None:
                    raise RuntimeError(f"Writer exited before reaching {marker}: {child.returncode}")
                if time.monotonic() >= deadline:
                    raise TimeoutError(f"Writer stalled before {marker}")
                time.sleep(0.025)
            child.kill()
            if child.wait(timeout=15) != -signal.SIGKILL:
                raise RuntimeError("Writer survived its crash boundary")
        finally:
            if child.poll() is None:
                child.kill()
                child.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jolt", required=True, type=Path)
    parser.add_argument("--jvm-root", required=True, type=Path)
    parser.add_argument("--jvm-cp", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    jolt = [str(args.jolt.resolve())]
    upstream = args.jvm_root.resolve()
    cp = os.pathsep.join([str(upstream / "target/classes"), classpath_for(upstream, upstream, args.jvm_cp)])
    jvm = ["java", "--enable-native-access=ALL-UNNAMED", *JAVA_OPENS, "-cp", cp, "clojure.main"]
    args.output.mkdir(exist_ok=True, parents=True)
    root = Path(tempfile.mkdtemp(prefix="wal-", dir=args.output.resolve()))
    public = str(HERE / "wal-public.clj")
    native = str(HERE / "wal-cut.jolt")

    def run(cmd):
        subprocess.run(cmd, cwd=PROJECT, check=True, timeout=150)

    def read(engine, db, profile, name):
        out = root / f"{name}.edn"
        run([*engine, public, "read", db, profile, out])
        return out.read_text()

    for profile in ("strict", "relaxed", "extra"):
        results = {}
        for implementation, engine in (("jolt", jolt), ("jvm", jvm)):
            db = root / f"{implementation}-{profile}"
            marker = root / f"ack-{implementation}-{profile}"
            run([*engine, public, "seed", db, profile, marker])
            if implementation == "jolt":
                prefix = read(engine, db, profile, f"seed-{profile}")
                if profile == "strict":
                    seed = root / "strict-seed"
                    shutil.copytree(db, seed)
            kill_at_boundary([*engine, public, "ack", db, profile, marker], marker)
            results[implementation] = read(engine, db, profile, f"reopen-{implementation}-{profile}")
        assert results["jvm"] == results["jolt"], results
        assert '[["new" 9]]' in results["jolt"], results
        print(f"{profile}: acknowledged transaction recovered on both runtimes", flush=True)
        if profile == "strict":
            committed, prior = results["jvm"], prefix

    for boundary, expected in (("flushed", committed), ("torn", prior)):
        db = root / f"cut-{boundary}"
        shutil.copytree(seed, db)
        journal = db / "datalevin.jolt.wal"
        before = journal.stat().st_size
        marker = root / f"marker-{boundary}"
        kill_at_boundary([*jolt, native, boundary, db, marker], marker)
        assert journal.stat().st_size > before
        raw = root / f"unrecovered-{boundary}.edn"
        run([*jolt, native, "raw", db, raw])
        assert raw.read_text() == "[7 nil]", raw.read_text()
        actual = read(jolt, db, "strict", f"recovered-{boundary}")
        assert actual == expected, (boundary, actual, expected)
        assert read(jolt, db, "strict", f"second-reopen-{boundary}") == expected
        if boundary == "torn":
            assert journal.stat().st_size == before
        print(f"{boundary}: verified pre-recovery LMDB and two independent reopens", flush=True)

    db = root / "checksum"
    shutil.copytree(seed, db)
    journal = db / "datalevin.jolt.wal"
    with journal.open("r+b") as f:
        f.seek(27)
        original = f.read(1)
        f.seek(27)
        f.write(bytes([original[0] ^ 1]))
    invalid = subprocess.run([*jolt, public, "read", db, "strict", root / "invalid.edn"],
                             cwd=PROJECT, capture_output=True, text=True, timeout=120)
    assert invalid.returncode != 0 and "checksum" in (invalid.stdout + invalid.stderr).lower(), invalid
    print(f"Checksum corruption rejected. Receipts in {root}", flush=True)


if __name__ == "__main__":
    main()
