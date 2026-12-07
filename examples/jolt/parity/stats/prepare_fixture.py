"""Apply the upstream STATS-CEB translator to the 24-row parity fixture."""
import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile


HERE = Path(__file__).resolve().parent
TRANSLATOR = HERE.parents[3] / "benchmarks/stats-ceb/scripts/prepare.py"
SQL_SHA256 = "8c4f9dca3e4aef8f7d86a3662739e3c2bfa3caec01b23f30b143325a306f86a3"


def prepare(sql, root):
    dataset = root / "artifact/datasets/stats_simplified"
    dataset.mkdir(parents=True)
    workload = root / "artifact/workloads/stats_CEB/stats_CEB.sql"
    workload.parent.mkdir(parents=True)
    workload.write_bytes(sql)
    for table, rows in json.loads((HERE / "tables.json").read_text()).items():
        with (dataset / f"{table}.csv").open("w", newline="") as out:
            csv.writer(out).writerows(rows)
    subprocess.run([sys.executable, str(TRANSLATOR)], check=True,
                   env={**os.environ, "STATS_OUT": str(root)})


def fixture_edn(root):
    schema, tx = [], []
    for table, metadata in json.loads((root / "tables.json").read_text()).items():
        columns = metadata["columns"]
        for column in columns:
            value_type = ":db.type/ref" if column in metadata["references"] else ":db.type/long"
            unique = " :db/unique :db.unique/identity" if column == "Id" else ""
            schema.append(f":{table}/{column} {{:db/valueType {value_type}{unique}}}")
        for row in (root / f"{table}.tsv").read_text().splitlines():
            entity, *values = row.split("\t")
            tx.extend(f"[:db/add {entity} :{table}/{column} {value}]"
                      for column, value in zip(columns, values) if value)
    queries = [f"[{binding['id']} {binding['query']}]"
               for binding in json.loads((root / "workload.json").read_text())]
    return ("{:schema {" + "\n".join(schema) + "} :tx [" + "\n".join(tx)
            + "] :queries [" + "\n".join(queries) + "]}\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("sql", type=Path, help="pinned upstream stats_CEB.sql")
    parser.add_argument("output", type=Path, help="output fixture EDN")
    parser.add_argument("--prepared", type=Path, help="keep the generated TSVs in a fresh directory for the native importer")
    args = parser.parse_args()
    sql = args.sql.read_bytes()
    if hashlib.sha256(sql).hexdigest() != SQL_SHA256:
        parser.error("SQL differs from the workload pinned by the upstream verifier")
    if args.prepared is not None:
        args.prepared.mkdir()
        prepare(sql, args.prepared)
        args.output.write_text(fixture_edn(args.prepared))
        return
    with tempfile.TemporaryDirectory() as temporary:
        root = Path(temporary)
        prepare(sql, root)
        args.output.write_text(fixture_edn(root))


if __name__ == "__main__":
    main()
