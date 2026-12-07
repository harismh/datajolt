"""Create a related, partially missing typed fixture for the native converter."""
from pathlib import Path
from struct import pack
import sys

directory = Path(sys.argv[1])
directory.mkdir(parents=True, exist_ok=True)
(directory / "schema.tsv").write_text(":film/name s\n:film/year l\n:credit/film r\n")
with (directory / "facts.bin").open("wb") as out:
    for eid, attribute, value in (
        (1, 0, "Second"), (1, 1, 2002), (2, 0, "First"), (2, 1, 2001),
        (3, 0, "Uncredited"), (50, 2, 1), (51, 2, 2), (52, 2, 2),
    ):
        out.write(pack(">QB", eid, attribute))
        if isinstance(value, str):
            payload = value.encode("utf-8")
            out.write(pack(">I", len(payload)))
            out.write(payload)
        else:
            out.write(pack(">q", value))
