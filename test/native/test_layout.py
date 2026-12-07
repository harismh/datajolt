#!/usr/bin/env python3
"""Exercise mixed-width import, mapping and the public Jolt reader on tiny data."""
import argparse
import os
from pathlib import Path
import shlex
import shutil
import struct
import subprocess
import sys
import tempfile
import time

TESTS = Path(__file__).resolve().parent
NATIVE = TESTS.parents[1] / "src/native"
JOLT_PROJECT = TESTS.parent / "jolt"
MAGIC = "DTLV-JOLT-BULK-MIXED-LE-V2"


def check(ok, message):
    if not ok:
        raise RuntimeError(message)


def fact(entity, attr, value, typ):
    head = struct.pack(">QB", entity, attr)
    if typ == "s":
        data = value.encode("utf-8")
        return head + struct.pack(">I", len(data)) + data
    if typ == "r":
        return head + struct.pack(">Q", value)
    return head + struct.pack(">q", value)


def fixture(root):
    schema = root / "schema.tsv"
    schema.write_text(":fact/text\ts\n:fact/narrow\tr\n:fact/wide\tr\n:fact/score\tl\n")
    wire = root / "facts.bin"
    rows = [
        (1, 0, "first", "s"), (1, 1, 2, "r"),
        (1, 3, -(1 << 63), "l"),
        (2, 0, "second", "s"), (2, 1, (1 << 32) - 1, "r"),
        (2, 2, (1 << 32) + 9, "r"), (2, 3, -1, "l"),
        (3, 2, (1 << 32) + 5, "r"), (3, 3, (1 << 63) - 1, "l"),
        (4, 1, 7, "r"),
    ]
    wire.write_bytes(b"".join(fact(*row) for row in rows))
    return schema, wire, rows


def import_store(importer, wire, schema, dest, force_wide=False):
    command = [str(importer), str(wire), str(schema), str(dest)]
    if force_wide:
        command.append("--force-wide")
    started = time.perf_counter()
    subprocess.run(command, check=True, timeout=30, capture_output=True, text=True)
    return time.perf_counter() - started


def parse_catalog(store):
    rows = (store / "catalog.tsv").read_text().splitlines()
    magic, facts = rows[0].split("\t")
    columns = {}
    for row in rows[1:]:
        name, typ, width, lo, hi, count = row.split("\t")
        columns[name] = (typ, int(width), int(lo), int(hi), int(count))
    return magic, int(facts), columns


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    ap.add_argument("--cxx", default=os.environ.get("CXX", "c++"))
    ap.add_argument("--dlmdb", default=os.environ.get("DATALEVIN_DLMDB_LIBRARY"))
    args = ap.parse_args()
    if not args.dlmdb:
        ap.error("set DATALEVIN_DLMDB_LIBRARY or pass --dlmdb")
    compiler = shlex.split(args.cxx)
    with tempfile.TemporaryDirectory(prefix="dtlv-jolt-layout-") as temp:
        root = Path(temp)
        importer = root / "import"
        cpp_test = root / "layout-test"
        subprocess.run([*compiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror",
                        "-o", importer, NATIVE / "import.cpp"], check=True, timeout=90)
        subprocess.run([*compiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror",
                        "-I", NATIVE, "-o", cpp_test, TESTS / "test_layout.cpp"], check=True, timeout=90)
        cpp_run = subprocess.run([cpp_test], check=True, capture_output=True, text=True, timeout=30)
        check("LAYOUT-CPP-PASSED" in cpp_run.stdout, "C++ width boundary checks failed")

        schema, wire, rows = fixture(root)
        narrow_store, wide_store, corrupt_store = (root / "narrow", root / "force-wide", root / "corrupt")
        narrow_s = import_store(importer, wire, schema, narrow_store)
        wide_s = import_store(importer, wire, schema, wide_store, force_wide=True)
        magic, fact_count, columns = parse_catalog(narrow_store)
        check(magic == MAGIC and fact_count == len(rows), "unexpected mixed-width catalog header")
        check(columns[":fact/text"][1] == 4, "string offsets did not select u32")
        check(columns[":fact/narrow"][1] == 4, "narrow refs did not select u32")
        check(columns[":fact/wide"][1] == 8, "reference above UINT32_MAX was truncated")
        check(columns[":fact/score"][1] == 8, "signed long column was narrowed")
        _, _, forced_columns = parse_catalog(wide_store)
        check(all(meta[1] == 8 for meta in forced_columns.values()), "forced-wide fixture not all u64")

        shutil.copytree(narrow_store, corrupt_store)
        lines = (corrupt_store / "catalog.tsv").read_text().splitlines()
        fields = lines[1].split("\t")
        fields[2] = "3"
        lines[1] = "\t".join(fields)
        (corrupt_store / "catalog.tsv").write_text("\n".join(lines) + "\n")

        dynamic = ["-dynamiclib"] if sys.platform == "darwin" else ["-shared", "-fPIC"]
        library = root / ("libdtlv_columns.dylib" if sys.platform == "darwin" else "libdtlv_columns.so")
        subprocess.run([*compiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror",
                        "-pthread", *dynamic, "-o", library, NATIVE / "query.cpp"], check=True, timeout=120)
        env = os.environ.copy()
        env.update({"DATALEVIN_DLMDB_LIBRARY": args.dlmdb,
                    "DATALEVIN_JOLT_COLUMNS_LIBRARY": str(library),
                    "JOLT_LAYOUT_NARROW": str(narrow_store),
                    "JOLT_LAYOUT_WIDE": str(wide_store),
                    "JOLT_LAYOUT_CORRUPT": str(corrupt_store)})
        result = subprocess.run([args.jolt, "repl"], input='(load-file "../native/test_layout.clj")\n:repl/quit\n',
                                text=True, cwd=JOLT_PROJECT, env=env, capture_output=True, timeout=90)
        check(result.returncode == 0 and "LAYOUT-REPL-PASSED" in result.stdout,
              "Jolt REPL layout checks failed:\n" + result.stdout + result.stderr)
        check(":wide-reference true" in result.stdout, "Jolt REPL did not report wide value check")
        print({"result": "LAYOUT-ALL-PASSED", "facts": fact_count,
               "widths": {k: v[1] for k, v in columns.items()},
               "forced_widths": {k: v[1] for k, v in forced_columns.items()},
               "narrow_import_s": round(narrow_s, 6), "forced_wide_import_s": round(wide_s, 6),
               "fixture_bytes": wire.stat().st_size, "jolt_repl": "passed"})


if __name__ == "__main__":
    main()
