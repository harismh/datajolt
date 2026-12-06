"""Convert the eight prepared STATS TSVs to an immutable V2 column snapshot."""

import argparse
import ctypes
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import tempfile


TABLES = {
    "badges": "Id UserId Date",
    "comments": "Id PostId Score CreationDate UserId",
    "postHistory": "Id PostHistoryTypeId PostId CreationDate UserId",
    "postLinks": "Id CreationDate PostId RelatedPostId LinkTypeId",
    "posts": "Id PostTypeId CreationDate Score ViewCount OwnerUserId AnswerCount CommentCount FavoriteCount LastEditorUserId",
    "tags": "Id Count ExcerptPostId",
    "users": "Id Reputation CreationDate Views UpVotes DownVotes",
    "votes": "Id PostId VoteTypeId CreationDate UserId BountyAmount",
}
REFS = {column: table for table, columns in {
    "users": ("UserId", "OwnerUserId", "LastEditorUserId"),
    "posts": ("PostId", "RelatedPostId", "ExcerptPostId"),
}.items() for column in columns}
BASES = {table: (i + 1) << 32 for i, table in enumerate(TABLES)}
INT = re.compile(rb"-?(?:0|[1-9][0-9]*)")
LONG_MIN, LONG_MAX = -(1 << 63), (1 << 63) - 1
MAX_MANIFEST = 16 * 1024
RECORD = struct.Struct(">QBq")


def distinct_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate manifest key {key!r}")
        result[key] = value
    return result


def manifest(source):
    with (source / "tables.json").open("rb") as file:
        raw = file.read(MAX_MANIFEST + 1)
    if len(raw) > MAX_MANIFEST:
        raise ValueError("tables.json exceeds size limit")
    tables = json.loads(raw, object_pairs_hook=distinct_object)
    if not isinstance(tables, dict) or set(tables) != set(TABLES):
        raise ValueError("tables.json must describe all eight STATS tables")
    for name, spec in tables.items():
        expected_cols = TABLES[name].split()
        if not isinstance(spec, dict) or set(spec) != {"columns", "references", "rows"}:
            raise ValueError(f"{name}: invalid table metadata")
        cols = spec["columns"]
        if (not isinstance(cols, list) or not cols or cols[0] != "Id"
                or any(not isinstance(col, str) or col not in expected_cols for col in cols)
                or len(set(cols)) != len(cols)):
            raise ValueError(f"{name}: invalid prepared STATS columns")
        expected_refs = {column: REFS[column] for column in cols if column in REFS}
        if spec["references"] != expected_refs:
            raise ValueError(f"{name}: references differ from prepared STATS")
        if type(spec["rows"]) is not int or not 0 <= spec["rows"] <= 1 << 32:
            raise ValueError(f"{name}: invalid row count")
    return tables


def integer(raw, label):
    if not INT.fullmatch(raw):
        raise ValueError(f"{label}: expected a decimal integer")
    value = int(raw)
    if not LONG_MIN <= value <= LONG_MAX:
        raise ValueError(f"{label}: integer outside signed 64-bit range")
    return value


def write_table(source, out, table, spec, columns):
    width = len(columns) + 1
    # Twenty bytes per signed 64-bit field, plus delimiter/line ending.
    limit = 21 * width + 2
    counts = [0] * len(columns)
    rows = 0
    with (source / f"{table}.tsv").open("rb") as file:
        while raw := file.readline(limit + 1):
            rows += 1
            label = f"{table}.tsv:{rows}"
            if rows > spec["rows"]:
                raise ValueError(f"{label}: row count exceeds manifest")
            if len(raw) > limit or not raw.endswith(b"\n"):
                raise ValueError(f"{label}: overlong or unterminated record")
            fields = raw.removesuffix(b"\n").removesuffix(b"\r").split(b"\t")
            if len(fields) != width:
                raise ValueError(f"{label}: expected {width} fields, got {len(fields)}")
            entity = integer(fields[0], f"{label}:entity")
            key = integer(fields[1], f"{label}:Id")
            if not -(1 << 31) <= key < 1 << 31 or entity != BASES[table] + (1 << 31) + key:
                raise ValueError(f"{label}: entity does not encode the original Id")
            for i, ((column, ordinal, kind), raw_value) in enumerate(zip(columns, fields[1:])):
                if not raw_value:
                    continue
                value = key if column == "Id" else integer(raw_value, f"{label}:{column}")
                if kind == "r" and not 0 <= value - BASES[REFS[column]] < 1 << 32:
                    raise ValueError(f"{label}:{column}: reference is outside its target table")
                out.write(RECORD.pack(entity, ordinal, value))
                counts[i] += 1
    if rows != spec["rows"]:
        raise ValueError(f"{table}: expected {spec['rows']} rows, got {rows}")
    return {"rows": rows, "facts": sum(counts)}, counts


def publish(source, output):
    """Same-filesystem atomic rename that fails if even an empty target exists."""
    libc = ctypes.CDLL(None, use_errno=True)
    src, dst = os.fsencode(source), os.fsencode(output)
    if sys.platform == "darwin":
        rename = libc.renamex_np
        rename.argtypes = (ctypes.c_char_p, ctypes.c_char_p, ctypes.c_uint)
        result = rename(src, dst, 4)  # RENAME_EXCL
    elif sys.platform.startswith("linux"):
        rename = libc.renameat2
        rename.argtypes = (ctypes.c_int, ctypes.c_char_p, ctypes.c_int,
                           ctypes.c_char_p, ctypes.c_uint)
        result = rename(-100, src, -100, dst, 1)  # AT_FDCWD, RENAME_NOREPLACE
    else:
        raise ValueError("atomic STATS publication requires macOS or Linux")
    if result:
        code = ctypes.get_errno()
        raise OSError(code, os.strerror(code), output)


def snapshot(source, output, converter):
    tables = manifest(source)
    schema = []
    report = {}
    with tempfile.TemporaryDirectory(prefix=".stats-import-", dir=output.parent) as name:
        staging = Path(name)
        with (staging / "facts.bin").open("wb") as facts:
            for table in TABLES:
                fields = []
                for column in tables[table]["columns"]:
                    kind = "r" if column in REFS else "l"
                    fields.append((column, len(schema) + len(fields), kind))
                report[table], counts = write_table(source, facts, table, tables[table], fields)
                schema.extend((f":{table}/{column}", kind, count)
                              for (column, _, kind), count in zip(fields, counts))
        (staging / "schema.tsv").write_text("".join(f"{attr}\t{kind}\n" for attr, kind, _ in schema))
        native = staging / "native"
        subprocess.run([converter, staging / "facts.bin", staging / "schema.tsv", native],
                       check=True, stdout=subprocess.DEVNULL)
        total = sum(table["facts"] for table in report.values())
        lines = (native / "catalog.tsv").read_text().splitlines()
        header = lines[0].split("\t") if lines else []
        if header != ["DTLV-JOLT-BULK-MIXED-LE-V2", str(total)] or len(lines) != 1 + len(schema):
            raise ValueError("native catalog header or attribute count mismatch")
        for line, (attr, kind, count) in zip(lines[1:], schema):
            fields = line.split("\t")
            if len(fields) != 6 or fields[:2] != [attr, kind] or fields[-1] != str(count):
                raise ValueError(f"{attr}: native catalog attribute or fact count mismatch")
        if os.path.lexists(output):
            raise ValueError(f"output already exists: {output}")
        publish(native, output)
    return {"rows": sum(table["rows"] for table in report.values()), "facts": total, "tables": report}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("prepared", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--converter", required=True, type=Path)
    args = parser.parse_args()
    output = args.output.absolute()
    try:
        if os.path.lexists(output):
            raise ValueError(f"output already exists: {output}")
        result = snapshot(args.prepared, output, args.converter.resolve())
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"STATS import: {error}\n")
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
