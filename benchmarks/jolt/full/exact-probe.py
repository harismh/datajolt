#!/usr/bin/env python3
"""Build the reference access probe and replay it in an actual Jolt REPL."""
import argparse
import json
import os
from pathlib import Path
import shlex
import shutil
import struct
import subprocess
import sys
import tempfile

FULL = Path(__file__).resolve().parent
ROOT = FULL.parents[2]
NATIVE = ROOT / "src/native"
WIDTH = 1 << 20


def fixture(path):
    path.mkdir()
    values = bytearray(8 * WIDTH)
    occupied = bytearray(WIDTH // 8)

    def put(offset, ref, present=True):
        struct.pack_into("<Q", values, 8 * offset, ref)
        if present:
            occupied[offset // 8] |= 1 << (offset % 8)

    for i in range(0, WIDTH, 1024):
        put(i, 100)
        put(i + 1, 1_000_000)
    for offset, ref in [(63, 10017), (64, 10001), (1023, 10032),
                        (1024, 10009), (4096, 10001), (WIDTH - 1, 10029)]:
        put(offset, ref)
    put(200, 10001, False)  # Hole with nonzero backing value.
    put(201, 10001 + 4096)  # Same bucket as a requested key in the old hash.
    (path / "0.v").write_bytes(values)
    (path / "0.b").write_bytes(occupied)
    return sum(byte.bit_count() for byte in occupied)


def replay(args, root, directory, facts, baseline):
    for name in ("columns.hpp", "layout.hpp"):
        shutil.copyfile(NATIVE / name, root / name)
    shutil.copyfile(FULL / "exact-probe.cpp", root / "exact-probe.cpp")
    header = root / "ref_access.hpp"
    if baseline:
        ref = f"{args.baseline}:src/native/ref_access.hpp"
        if subprocess.run(["git", "cat-file", "-e", ref], cwd=ROOT, stderr=subprocess.DEVNULL).returncode:
            ref = f"{args.baseline}:examples/jolt/full/ref_access.hpp"
        with header.open("wb") as out:
            subprocess.run(["git", "show", ref],
                           cwd=ROOT, stdout=out, check=True, timeout=20)
    else:
        shutil.copyfile(NATIVE / "ref_access.hpp", header)
    library = root / ("probe.dylib" if sys.platform == "darwin" else "probe.so")
    shared = ["-dynamiclib"] if sys.platform == "darwin" else ["-shared", "-fPIC"]
    defines = ["-DDTLV_REF_BASELINE"] if baseline else []
    subprocess.run([*shlex.split(args.cxx), "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror",
                    *shared, *defines, root / "exact-probe.cpp", "-o", library],
                   check=True, timeout=60)
    phase = "baseline" if baseline else "candidate"
    code = '(load-file "full/exact-probe.clj")\n(exact-probe/check! ' + (
        f"{json.dumps(str(directory))} {facts} :{phase})\n"
    )
    env = {**os.environ, "DATALEVIN_EXACT_PROBE_LIBRARY": str(library)}
    result = subprocess.run([args.jolt, "repl"], input=code, env=env, cwd=FULL.parent,
                            text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=60)
    print(result.stdout, end="")
    marker = "EXACT-COUNT-RED" if baseline else "EXACT-COUNT-GREEN"
    if result.returncode or marker not in result.stdout:
        raise SystemExit(f"{phase} reference access probe did not finish")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    parser.add_argument("--cxx", default=os.environ.get("CXX", "c++"))
    parser.add_argument("--baseline", help="Optional prior Git revision for the red count control")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="dtlv-jolt-exact-ref-") as tmp:
        root = Path(tmp)
        directory = root / "fixture"
        facts = fixture(directory)
        if args.baseline:
            replay(args, root, directory, facts, True)
        replay(args, root, directory, facts, False)
