#!/usr/bin/env python3
"""Build and exercise the bulk importer and reader on isolated tiny databases."""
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


TESTS = Path(__file__).resolve().parent
NATIVE = TESTS.parents[1] / "src/native"
JOLT_PROJECT = TESTS.parent / "jolt"
TYPES = {
    ":a/x": "r", ":a/y": "r", ":a/name": "s", ":a/n": "l",
    ":b/y": "r", ":b/z": "r", ":c/z": "r", ":c/x": "r", ":c/case": "s",
    ":part/title": "s", ":part/score": "l", ":part/empty": "s",
    ":node/self": "r", ":node/peer": "r", ":node/name": "s",
    ":movie/title": "s", ":movie/year": "l", ":text/payload": "s",
    ":person/name": "s", ":person/place": "r", ":place/name": "s",
}
ATTRIBUTE_IDS = {name: i for i, name in enumerate(TYPES)}


def records():
    groups = {
        1: {":a/x": 100, ":a/y": 200, ":a/name": "Zulu", ":a/n": -10},
        2: {":a/x": 101, ":a/y": 201, ":a/name": "Able", ":a/n": 4},
        3: {":a/x": 102, ":a/y": 202, ":a/name": "Aardvark", ":a/n": -(2**63)},
        10: {":b/y": 200, ":b/z": 300},
        11: {":b/y": 201, ":b/z": 301},
        12: {":b/y": 202, ":b/z": 302},
        20: {":c/z": 300, ":c/x": 101, ":c/case": "cycle"},
        21: {":c/z": 301, ":c/x": 102, ":c/case": "cycle"},
        22: {":c/z": 302, ":c/x": 100, ":c/case": "cycle"},
        23: {":c/z": 300, ":c/x": 100, ":c/case": "extra"},
        24: {":c/z": 301, ":c/x": 101, ":c/case": "extra"},
        30: {":part/title": "\ue000"},
        31: {":part/title": "𐀀"},
        40: {":part/score": -(2**63)},
        41: {":part/score": -1},
        42: {":part/score": 2**63 - 1},
        43: {":part/score": 0},
        51: {":node/self": 51, ":node/peer": 51, ":node/name": "Zulu"},
        52: {":node/self": 51, ":node/peer": 52, ":node/name": "Aardvark"},
        61: {":movie/title": "Able"},
        62: {":movie/title": "Zulu", ":movie/year": 1995},
        63: {":movie/title": "Bce", ":movie/year": 2010},
        70: {":text/payload": 'a\0\n"\\🧪'},
        71: {":text/payload": ""},
        80: {":person/name": "Able fallback"},
        81: {":person/name": "Zulu stored", ":person/place": 510},
        82: {":person/name": "Bce wrong", ":person/place": 511},
        510: {":place/name": "matched"},
        511: {":place/name": "excluded"},
    }
    # Reverse attribute and entity order to exercise out-of-order input.
    return [
        (entity, attribute, value)
        for entity, attrs in reversed(groups.items())
        for attribute, value in reversed(attrs.items())
    ]


def fact(entity, attribute, value):
    prefix = struct.pack(">QB", entity, ATTRIBUTE_IDS[attribute])
    if TYPES[attribute] == "s":
        encoded = value.encode("utf-8")
        return prefix + struct.pack(">I", len(encoded)) + encoded
    return prefix + struct.pack(">q", value)


def write_reference(path, rows):
    value_types = {"s": ":db.type/string", "l": ":db.type/long", "r": ":db.type/ref"}
    schema = " ".join(
        f"{attribute} {{:db/valueType {value_types[kind]}}}"
        for attribute, kind in TYPES.items()
    )
    operations = "\n".join(
        f"[:db/add {entity} {attribute} {json.dumps(value, ensure_ascii=False)}]"
        for entity, attribute, value in rows
    )
    path.write_text("{:schema {" + schema + "} :facts [\n" + operations + "\n]}\n", encoding="utf-8")


def check(ok, message):
    if not ok:
        raise RuntimeError(message)


def rejection(importer, source, schema, target, expected):
    result = subprocess.run([importer, source, schema, target], capture_output=True, text=True, timeout=20)
    check(result.returncode != 0 and expected in result.stderr,
          f"Expected {expected!r} for {target.name}, got {result.returncode}: {result.stderr}")
    check(not target.exists(), f"Failed import published {target}")
    check(not list(target.parent.glob(target.name + ".loading-*")),
          f"Failed import left staging files for {target}")


def reference_fixture(root, importer):
    """Cross tile boundaries, collide reference buckets and leave absent datoms."""
    stream, schema, store = root / "refs.bin", root / "refs.tsv", root / "refs"
    schema.write_text(":dimension/selected\tl\n:fact/scattered\tr\n:fact/clustered\tr\n:fact/score\tl\n")
    keys = [1, 4097, 129, 65535]
    masks = [{k} for k in keys] + [{1, 4097}]
    rows = [[[] for _ in masks] for _ in range(2)]
    with stream.open("wb") as out:
        def put(e, attr, v):
            out.write(struct.pack(">QBq", e, attr, v))
        for k in keys:
            put(k, 0, k)
        extent = 5 * 65536 + 17
        for i in range(extent):
            entity = 200000 + i
            score = -i
            has_score = 2 <= i < extent - 3 and i % 19 != 0
            if has_score:
                put(entity, 3, score)
            for col, ref in enumerate([1 + (i * 37) % 8192, 1 + i // 64]):
                if i % 257 != 0:
                    put(entity, col + 1, ref)
                    if has_score:
                        for j, mask in enumerate(masks):
                            if ref in mask:
                                rows[col][j].append((entity, score))
    expected = root / "refs.edn"
    cases = []
    for col, attr in enumerate([":fact/scattered", ":fact/clustered"]):
        for mask, matches in zip(masks, rows[col]):
            values = " ".join(map(str, sorted(mask)))
            answer = f"[[{min(e for e, _ in matches)} {min(v for _, v in matches)}]]" if matches else "[]"
            cases.append(f"[{attr} [{values}] {answer}]")
    expected.write_text("[" + "\n".join(cases) + "]")
    subprocess.run([importer, stream, schema, store], check=True, timeout=20)
    return store, expected


def run(args):
    with tempfile.TemporaryDirectory(prefix="dtlv-jolt-bulk-test-") as temp:
        root = Path(temp)
        importer = root / "import"
        library = root / ("libdtlv_columns.dylib" if sys.platform == "darwin" else "libdtlv_columns.so")
        compiler = shlex.split(args.cxx)
        for test in ("test_domain", "test_job_ref", "test_job_plan",
                     "test_job_predicates", "test_job_sparse_ref",
                     "test_job_frequent_ref", "test_job_publication",
                     "test_ref_index", "test_zone_summary",
                     "test_candidate_spill", "test_job_parallel_scan"):
            executable = root / test
            subprocess.run([*compiler, "-std=c++17", "-O2", "-pthread", "-I", NATIVE, TESTS / (test + ".cpp"), "-o", executable],
                           check=True, timeout=90)
            subprocess.run([executable], check=True, timeout=20)
        subprocess.run([*compiler, "-std=c++17", "-O2", "-o", importer, NATIVE / "import.cpp"],
                       check=True, timeout=90)
        dynamic = ["-dynamiclib"] if sys.platform == "darwin" else ["-shared", "-fPIC"]
        subprocess.run([*compiler, "-std=c++17", "-O2", "-pthread", *dynamic, "-o", library, NATIVE / "query.cpp"],
                       check=True, timeout=90)

        schema = root / "schema.tsv"
        schema.write_text("".join(f"{name}\t{kind}\n" for name, kind in TYPES.items()), encoding="utf-8")
        rows = records()
        wire = b"".join(fact(*row) for row in rows)
        good_source = root / "facts.bin"
        good_source.write_bytes(wire)
        store = root / "bulk"
        subprocess.run([importer, good_source, schema, store], check=True, timeout=20)
        manifest = store / "catalog.tsv"
        published = manifest.read_bytes()
        check(published.splitlines()[0] == f"DTLV-JOLT-BULK-MIXED-LE-V2\t{len(rows)}".encode(),
              "Published catalog reported an unexpected fact count")

        bad = root / "bad.bin"
        for label, payload, message in (
            ("duplicate", wire + fact(*rows[0]), "Multiple facts"),
            ("conflicting", wire + fact(1, ":a/n", 777), "Multiple facts"),
            ("partial", wire + fact(900, ":movie/title", "incomplete")[:-1], "Truncated fact stream"),
            ("entity-zero", wire + fact(0, ":a/x", 100), "Invalid entity/attribute"),
            ("attribute-index", wire + struct.pack(">QBq", 1, 255, 1), "Invalid entity/attribute"),
            ("ref-zero", wire + fact(900, ":a/x", 0), "Invalid reference"),
            ("ref-negative", wire + fact(900, ":a/x", -1), "Invalid reference"),
        ):
            bad.write_bytes(payload)
            rejection(importer, bad, schema, root / label, message)

        partial_schema = root / "partial.tsv"
        partial_schema.write_bytes(schema.read_bytes() + b":partial\n")
        rejection(importer, good_source, partial_schema, root / "partial-schema", "Incomplete attribute schema")
        duplicate_schema = root / "duplicate.tsv"
        duplicate_schema.write_bytes(schema.read_bytes() + b":a/x\tr\n")
        rejection(importer, good_source, duplicate_schema, root / "duplicate-schema", "Duplicate attribute")
        overwrite = subprocess.run([importer, bad, schema, store], capture_output=True, text=True, timeout=20)
        check(overwrite.returncode != 0 and "Output already exists" in overwrite.stderr
              and manifest.read_bytes() == published, "Import changed an already published store")
        check(not list(root.glob("*.loading-*")), "Import left an unpublished staging directory")

        corrupt = root / "corrupt"
        shutil.copytree(store, corrupt)
        (corrupt / "0.v").write_bytes(b"")
        truncated_catalog = root / "truncated-catalog"
        shutil.copytree(store, truncated_catalog)
        (truncated_catalog / "catalog.tsv").write_bytes(published + b":extra\tr\t1\n")
        invalid_range = root / "invalid-range"
        shutil.copytree(store, invalid_range)
        lines = published.splitlines(keepends=True)
        first_column = lines[1].split(b"\t")
        first_column[3] = b"0"
        lines[1] = b"\t".join(first_column)
        (invalid_range / "catalog.tsv").write_bytes(b"".join(lines))
        reference = root / "reference.edn"
        write_reference(reference, rows)
        arguments = (store, corrupt, truncated_catalog, invalid_range, root / "missing",
                     reference, root / "reference-db")
        form = '(load-file "../native/test_bulk.clj")\n(bulk-test/check! ' + " ".join(
            json.dumps(str(path), ensure_ascii=False) for path in arguments
        ) + ")\n"
        wide_store, expected = reference_fixture(root, importer)
        form += '(bulk-test/check-references! ' + json.dumps(str(wide_store)) + ' ' + json.dumps(str(expected)) + ')\n'
        env = {**os.environ, "DATALEVIN_JOLT_COLUMNS_LIBRARY": str(library)}
        result = subprocess.run([args.jolt, "repl"], input=form, cwd=JOLT_PROJECT, env=env,
                                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=60)
        print(result.stdout, end="")
        check(result.returncode == 0 and "BULK-CHECK-PASSED" in result.stdout,
              "Bulk checks did not finish successfully in the Jolt REPL")
        check("REFERENCE-CHECK-PASSED" in result.stdout, "Wide reference checks did not finish")
        spill_dir = root / "spills"
        for usable in (False, True):
            if usable:
                spill_dir.mkdir()
            flag = "true" if usable else "false"
            probe = f'(load-file "../native/test_bulk.clj")\n(bulk-test/check-spill! {json.dumps(str(wide_store))} {flag})\n'
            spill_env = {**env, "TMPDIR": str(spill_dir)}
            run = subprocess.run([args.jolt, "repl"], input=probe, cwd=JOLT_PROJECT, env=spill_env,
                                 capture_output=True, text=True, timeout=30)
            check(run.returncode == 0 and f"SPILL-CHECK-PASSED {flag}" in run.stdout,
                  f"Forced spill probe failed: {run.stdout} {run.stderr}")
        check(not list(spill_dir.iterdir()), "Scratch files remained after the spill probe")
        print("Bounded spill, scratch failure and handle recovery checks passed")
        print("Bulk import atomicity and invalid-input checks passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    parser.add_argument("--cxx", default=os.environ.get("CXX", "c++"))
    run(parser.parse_args())
