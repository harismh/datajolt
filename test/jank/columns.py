#!/usr/bin/env python3
"""Exercise jank's binary layout against the C++ reference importer."""
from pathlib import Path
import os
import shlex
import shutil
import struct
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
V1 = b"DTLV-JOLT-BULK-LE64-V1"
SCHEMA = [
    (":fact/text", "s"), (":fact/narrow", "r"), (":fact/wide", "r"),
    (":fact/score", "l"), (":fact/ratio", "d"), (":fact/pair", "t"),
    (":fact/empty", "s"),
]


def fact(e, a, value):
    typ = SCHEMA[a][1]
    if typ == "s":
        payload = value.encode("utf-8")
        body = struct.pack(">I", len(payload)) + payload
    elif typ == "t":
        body = struct.pack(">qq", *value)
    else:
        body = struct.pack({"l": ">q", "r": ">Q", "d": ">d"}[typ], value)
    return struct.pack(">QB", e, a) + body


def run(*args, **kwargs):
    return subprocess.run(args, check=True, timeout=120, **kwargs)


def main():
    with tempfile.TemporaryDirectory(prefix="javelin-jank-columns-") as workdir:
        workdir = Path(workdir)
        importer = workdir / "import"
        run(*shlex.split(os.environ.get("CXX", "c++")), "-std=c++17", "-O2",
            "-o", importer, ROOT / "test/reference/columns/import.cpp")
        schema = workdir / "schema.tsv"
        schema.write_text("".join(f"{name}\t{typ}\n" for name, typ in SCHEMA))
        rows = [
            (17, 0, "a\x00b"), (1, 3, -(1 << 63)), (17, 2, (1 << 32) + 9),
            (2, 0, ""), (17, 5, (-3, (1 << 32) + 2)),
            (17, 3, (1 << 63) - 1), (2, 3, -1), (1, 0, "zürich"),
            (2, 1, (1 << 32) - 1), (17, 1, 7), (17, 4, 3.25),
            (2, 5, (0, -(1 << 63))), (1, 1, 2), (2, 4, -0.0),
        ]
        data = b"".join(fact(*row) for row in rows)
        facts = workdir / "facts.bin"
        facts.write_bytes(data)
        (workdir / "duplicate.bin").write_bytes(data + fact(2, 1, 9))
        (workdir / "truncated.bin").write_bytes(data[:-1])
        (workdir / "invalid-ref.bin").write_bytes(fact(1, 1, 0))
        (workdir / "invalid-entity.bin").write_bytes(fact(0, 3, 0))
        (workdir / "invalid-attr.bin").write_bytes(data + struct.pack(">QB", 1, 255))
        (workdir / "empty.bin").write_bytes(b"")
        (workdir / "extra-facts.bin").write_bytes(
            struct.pack(">QBqQBqQBI", 17, 0, -9, 129, 0, 0, 129, 1, 9) + b"elsewhere"
        )
        (workdir / "extra-schema.tsv").write_text(":fact/extra l\n:fact/word s\n")
        run(importer, facts, schema, workdir / "cpp")
        run(importer, facts, schema, workdir / "cpp-wide", "--force-wide")

        v1 = workdir / "v1"
        v1.mkdir()
        (v1 / "catalog.tsv").write_bytes(
            V1 + b"\t4\n:fact/narrow\tr\t2\t17\t2\n"
            b":fact/text\ts\t17\t17\t1\n:fact/score\tl\t2\t2\t1\n"
        )
        (v1 / "0.v").write_bytes(struct.pack("<16Q", (1 << 32) - 1, *[0] * 14, 7))
        (v1 / "0.b").write_bytes(b"\x01\x80")
        (v1 / "1.v").write_bytes(b"\x00" * 8)
        (v1 / "1.b").write_bytes(b"\x01")
        (v1 / "2.v").write_bytes(struct.pack("<q", -1))
        (v1 / "2.b").write_bytes(b"\x01")
        (v1 / "strings.bin").write_bytes(struct.pack(">I", 2) + b"V1")

        for store in ("bad-width", "bad-count", "bad-bitmap", "bad-value-size", "bad-string", "bad-postings",
                      "bad-occupancy", "bad-catalog-row"):
            shutil.copytree(workdir / "cpp", workdir / store)
        catalog = workdir / "bad-catalog-row" / "catalog.tsv"
        catalog.write_bytes(catalog.read_bytes() + b"\n")
        catalog = workdir / "bad-width" / "catalog.tsv"
        catalog.write_bytes(catalog.read_bytes().replace(b":fact/text\ts\t4", b":fact/text\ts\t3"))
        catalog = workdir / "bad-count" / "catalog.tsv"
        catalog.write_bytes(catalog.read_bytes().replace(b"\t14\n", b"\t15\n", 1))
        (workdir / "bad-bitmap" / "0.b").write_bytes(b"")
        (workdir / "bad-occupancy" / "0.b").write_bytes(b"\x03\x00\x80")
        (workdir / "bad-value-size" / "0.v").write_bytes(b"")
        (workdir / "bad-string" / "strings.bin").write_bytes(b"")
        corrupt_index = workdir / "bad-postings" / "jank-ref-index"
        corrupt_index.mkdir()
        (corrupt_index / "1.refs").write_bytes(
            b"DLVJREF1" + struct.pack("<7Q", 3, 3, 1, 7, 17, (1 << 32) - 1, 2)
        )

        cli = workdir / "cli"
        imported = run(ROOT / "script/jank-import", "facts.bin", "schema.tsv", cli, "--force-wide",
                       cwd=workdir, text=True, capture_output=True)
        assert imported.stdout.strip() == "14 facts", imported.stdout
        prepared = run(ROOT / "script/jank-prepare-ref-index", cli, cwd=workdir,
                       text=True, capture_output=True)
        assert "2 reference indexes with 4 postings" in prepared.stdout, prepared.stdout
        run(ROOT / "script/jank", "run", ROOT / "test/jank/columns.jank", "--", workdir, cwd=ROOT)
        assert not (workdir / "rejected").exists()
        assert not list(workdir.rglob("*.loading-*"))
        narrow_index = workdir / "jank" / "jank-ref-index" / "1.refs"
        assert narrow_index.read_bytes() == (
            b"DLVJREF1" + struct.pack("<7Q", 3, 2, 1, 7, 17, (1 << 32) - 1, 2)
        )
        for actual, expected in [("jank", "cpp"), ("jank-wide", "cpp-wide"), ("cli", "cpp-wide")]:
            files = sorted(file.name for file in (workdir / expected).iterdir())
            assert files == sorted(file.name for file in (workdir / actual).iterdir() if file.is_file())
            for name in files:
                assert (workdir / actual / name).read_bytes() == (workdir / expected / name).read_bytes(), name


if __name__ == "__main__":
    main()
