"""Make a bounded original STATS subset crossing the loader's 10,000-row batch."""

import argparse
from itertools import islice
import json
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()

    tables = json.loads((args.source / "tables.json").read_text())
    args.destination.mkdir()
    expected_facts = 0
    for table, spec in tables.items():
        maximum = 10_001 if table == "badges" else 32
        with (args.source / f"{table}.tsv").open("rb") as source, (
            args.destination / f"{table}.tsv"
        ).open("wb") as out:
            rows = 0
            for line in islice(source, maximum):
                out.write(line)
                fields = line.rstrip(b"\r\n").split(b"\t")[1:]
                assert len(fields) == len(spec["columns"]), table
                expected_facts += sum(bool(value) for value in fields)
                rows += 1
        spec["rows"] = rows
    (args.destination / "tables.json").write_text(json.dumps(tables))
    print(sum(spec["rows"] for spec in tables.values()), "rows,", expected_facts, "facts")


if __name__ == "__main__":
    main()
