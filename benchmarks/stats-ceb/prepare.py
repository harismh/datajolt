#!/usr/bin/env python3
"""Prepare the pinned STATS-CEB workload for the Javelin column engine.

The generated files live under target/jank/stats-ceb by default and are ignored
by git. Set STATS_CEB_ARCHIVE to reuse an already-downloaded upstream tarball.
"""
import csv
import hashlib
import json
import os
import re
import struct
import subprocess
import tarfile
import tempfile
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCES = json.loads(Path(__file__).with_name("sources.json").read_text())
PIN = SOURCES["revision"]
URL = f"https://codeload.github.com/Nathaniel-Han/End-to-End-CardEst-Benchmark/tar.gz/{PIN}"
OUT = Path(os.environ.get("STATS_OUT", ROOT / "target/jank/stats-ceb")).resolve()
REFERENCES = {c: t for t, cols in {"users": ["UserId", "OwnerUserId", "LastEditorUserId"],
                                    "posts": ["PostId", "RelatedPostId", "ExcerptPostId"]}.items()
              for c in cols}


def get_artifact(work):
    artifact = work / "artifact"
    source = Path(os.environ["STATS_CEB_ARCHIVE"]) if os.environ.get("STATS_CEB_ARCHIVE") else None
    if source is None:
        source = work / "artifact.tgz"
        print(f"Downloading pinned STATS-CEB source {PIN}...", flush=True)
        urllib.request.urlretrieve(URL, source)
    prefix = f"End-to-End-CardEst-Benchmark-{PIN}/"
    # Pin the content of the eight tables and answer file, independent of
    # archive compression. Only write paths from the checked-in manifest.
    with tarfile.open(source, "r:gz") as archive:
        for name, expected in SOURCES["sha256"].items():
            member = archive.getmember(prefix + name)
            if not member.isfile():
                raise ValueError(f"Expected a regular file for {name}")
            with archive.extractfile(member) as stream:
                data = stream.read()
            if hashlib.sha256(data).hexdigest() != expected:
                raise ValueError(f"Wrong SHA-256 for {name}")
            target = artifact / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
    return artifact, source


def eid(tables, table, key):
    if not -(2**31) <= key < 2**31:
        raise ValueError(f"STATS id outside 32-bit range: {table} {key}")
    return (tables.index(table) + 1) * 2**32 + 2**31 + key


def scalar(tables, column, value):
    if column in ("Date", "CreationDate"):
        dt = datetime.fromisoformat(value)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return int(dt.timestamp())
    if column in REFERENCES:
        return eid(tables, REFERENCES[column], int(value))
    return int(value)


def be_fact(stream, entity, attr, value, typ):
    stream.write(struct.pack(">QB", entity, attr))
    if typ == "r":
        if value <= 0:
            raise ValueError(f"Invalid dangling reference encoding: {value}")
        stream.write(struct.pack(">Q", value))
    else:
        stream.write(struct.pack(">q", value))


def translate_queries(artifact, tables_meta, tables):
    templates, work = {}, []
    sql_path = artifact / "workloads/stats_CEB/stats_CEB.sql"
    for line_no, line in enumerate(sql_path.read_text().splitlines(), 1):
        if not line.strip():
            continue
        try:
            answer, sql = line.split("||", 1)
            match = re.fullmatch(r"SELECT COUNT\(\*\) FROM (.+?) WHERE (.+);", sql.strip(), re.I)
            if not match:
                raise ValueError("unrecognized COUNT SQL")
            tables_used = {}
            for table_alias in match[1].split(","):
                table, alias = re.fullmatch(r"(\w+)\s+as\s+(\w+)", table_alias.strip(), re.I).groups()
                if table not in tables_meta:
                    raise ValueError(f"unknown table {table}")
                tables_used[alias] = table
            parent = {}

            def root(x):
                if x not in parent:
                    parent[x] = x
                if x != parent[x]:
                    parent[x] = root(parent[x])
                return parent[x]

            joins, restrictions = [], []
            for condition in re.split(r"\s+AND\s+", match[2], flags=re.I):
                parts = re.fullmatch(r"(\w+\.\w+)\s*(<=|>=|=|<|>)\s*(.+)", condition.strip())
                if not parts:
                    raise ValueError(f"unrecognized condition {condition}")
                left, operator, right = parts.groups()
                if re.fullmatch(r"\w+\.\w+", right):
                    if operator != "=":
                        raise ValueError("non-equality join")
                    parent[root(right)] = root(left)
                    joins.append(tuple(sorted((left, right))))
                else:
                    restrictions.append((left, operator, right))
            slots = {}
            for col in parent:
                if col.endswith(".Id"):
                    slots[root(col)] = "?row_" + col.split(".")[0]
            for col in parent:
                slots.setdefault(root(col), "?join_" + root(col).replace(".", "_"))
            # Each alias needs a real row, even when a foreign key dangles.
            clauses = []
            for alias, table in tables_used.items():
                clauses.append(f"[?row_{alias} :{table}/Id ?pk_{alias}]")
            for col in parent:
                alias, name = col.split(".")
                if name != "Id":
                    if name not in REFERENCES:
                        raise ValueError(f"unsupported joined attribute {name}")
                    clauses.append(f"[?row_{alias} :{tables_used[alias]}/{name} {slots[root(col)]}]")
            filtered = set()
            for col, operator, literal in restrictions:
                alias, name = col.split(".")
                if name not in tables_meta[tables_used[alias]]["columns"]:
                    raise ValueError(f"unknown filtered column {col}")
                literal = literal.removesuffix("::timestamp").strip("'")
                value = scalar(tables, name, literal)
                var = "?f_" + col.replace(".", "_")
                if col not in filtered:
                    clauses.append(f"[?row_{alias} :{tables_used[alias]}/{name} {var}]")
                    filtered.add(col)
                clauses.append(f"[({operator} {var} {value})]")
            shape = tuple(sorted(joins))
            family = templates.setdefault(shape, f"T{len(templates)+1:02d}")
            query = "[:find " + " ".join("?row_" + a for a in tables_used) + " :where " + " ".join(clauses) + "]"
            work.append({"id": len(work) + 1, "template": family, "joins": shape,
                         "sql": sql, "expected_count": int(answer), "query": query})
        except Exception as exc:
            raise ValueError(f"SQL line {line_no}: {exc}") from exc
    if len(work) != 146:
        raise ValueError(f"Expected 146 SQL bindings, found {len(work)}")
    return work


def write_queries(path, work):
    # Clojure/Jank EDN vector/maps; generated query forms are already EDN literals.
    rows = []
    for q in work:
        rows.append("{:id %d :template %s :expected-count %d :query %s}" %
                    (q["id"], json.dumps(q["template"]), q["expected_count"], q["query"]))
    path.write_text("[\n" + "\n".join(rows) + "\n]\n")


def main():
    columns = OUT / "columns"
    if columns.exists():
        raise FileExistsError(f"Refusing to overwrite existing Javelin columns at {columns}; "
                              "set STATS_OUT to a fresh directory")
    OUT.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="stats-ceb-source-") as tmp:
        artifact, archive_path = get_artifact(Path(tmp))
        source = artifact / "datasets/stats_simplified"
        tables = sorted(path.stem for path in source.glob("*.csv"))
        if not tables:
            raise RuntimeError("Pinned archive contains no simplified STATS CSVs")
        table_meta, schema = {}, []
        attr_indices, attr_types = {}, []
        for table in tables:
            with (source / f"{table}.csv").open(newline="", encoding="utf-8") as f:
                reader = csv.DictReader(f)
                cols = reader.fieldnames
                if not cols or cols[0] != "Id":
                    raise ValueError(f"{table}.csv must start with Id")
                references = {c: REFERENCES[c] for c in cols if c in REFERENCES}
                table_meta[table] = {"columns": cols, "references": references, "rows": 0}
                for col in cols:
                    attr = f":{table}/{col}"
                    attr_indices[(table, col)] = len(attr_types)
                    typ = "r" if col in REFERENCES else "l"
                    attr_types.append(typ)
                    schema.append(f"{attr}\t{typ}\n")
        schema_path = OUT / "schema.tsv"
        schema_path.write_text("".join(schema), encoding="utf-8")
        facts_path = OUT / "facts.bin"
        facts_count = 0
        with facts_path.open("wb") as facts:
            for table in tables:
                path = source / f"{table}.csv"
                metadata = table_meta[table]
                seen = set()
                with path.open(newline="", encoding="utf-8") as f:
                    reader = csv.DictReader(f)
                    for row in reader:
                        key = int(row["Id"])
                        if key in seen:
                            raise ValueError(f"Duplicate primary key {table}/{key}")
                        seen.add(key)
                        entity = eid(tables, table, key)
                        for col in metadata["columns"]:
                            text = row[col]
                            if text == "":  # Preserve SQL NULL as absence of a fact.
                                continue
                            value = scalar(tables, col, text)
                            be_fact(facts, entity, attr_indices[(table, col)], value,
                                    attr_types[attr_indices[(table, col)]])
                            facts_count += 1
                metadata["rows"] = len(seen)
        workload = translate_queries(artifact, table_meta, tables)
        source_hashes = {"archive.sha256": hashlib.sha256(archive_path.read_bytes()).hexdigest(),
                         **SOURCES["sha256"]}
        write_queries(OUT / "queries.edn", workload)
        (OUT / "workload.json").write_text(json.dumps(workload, indent=2) + "\n")
        templates = sorted({q["template"] for q in workload})
        metadata = {
            "source": "Nathaniel-Han/End-to-End-CardEst-Benchmark",
            "revision": PIN,
            "source_sha256": source_hashes,
            "facts": facts_count,
            "query_count": len(workload),
            "template_count": len(templates),
            "queries": [{"id": q["id"], "template": q["template"],
                         "expected_count": q["expected_count"]} for q in workload],
            "tables": table_meta,
            "input": {"facts": "facts.bin", "schema": "schema.tsv",
                      "queries": "queries.edn", "columns": "columns"},
        }
        (OUT / "metadata.json").write_text(json.dumps(metadata, indent=2) + "\n")
        print(f"Prepared {facts_count} facts, {len(workload)} queries, "
              f"{len(templates)} templates, {sum(t['rows'] for t in table_meta.values())} rows at {OUT}", flush=True)
        subprocess.run([str(ROOT / "script/jank-import"), str(facts_path), str(schema_path), str(columns)],
                       cwd=ROOT, check=True)
        subprocess.run([str(ROOT / "script/jank-prepare-ref-index"), str(columns)], cwd=ROOT, check=True)
        print("Imported Javelin columns and prepared reference indexes.", flush=True)


if __name__ == "__main__":
    main()
