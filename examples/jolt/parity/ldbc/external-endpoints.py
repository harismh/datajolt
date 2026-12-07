#!/usr/bin/env python3
"""Independently check the mandatory IC14 endpoints against the original SF1 Person source."""
import argparse
import csv
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("sf1", type=Path)
parser.add_argument("native", type=Path, help="CSV from external-ic14.clj")
args = parser.parse_args()
table = args.sf1 / "graphs/csv/raw/composite-merged-fk/dynamic/Person"
people = set()
for part in sorted(table.glob("part-*.csv")):
    with part.open(newline="", encoding="utf-8") as file:
        for row in csv.DictReader(file, delimiter="|"):
            if row["explicitlyDeleted"].strip().lower() != "true":
                people.add(int(row["id"]))
assert len(people) == 10237, len(people)
with args.native.open(newline="", encoding="utf-8") as file:
    cases = list(csv.DictReader(file))
assert {int(r["selection"]) for r in cases} == set(range(10)) and len(cases) == 10
for r in cases:
    present = [int(r[k]) in people for k in ("left", "right")]
    assert present == [r[k] == "true" for k in ("left_present", "right_present")], r
    assert not all(present) and int(r["result_count"]) == 0, r
print(f"{len(cases)} external IC14 empty results follow from the original {len(people)} Person rows")
