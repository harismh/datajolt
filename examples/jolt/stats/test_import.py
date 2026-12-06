"""Check publication, malformed-input rejection and public Jolt reopen."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


HERE = Path(__file__).resolve().parent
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

def eid(table, key):
    return (sorted(TABLES).index(table) + 1) * 2**32 + 2**31 + key


def fixture(root):
    root.mkdir()
    reference = eid("users", 99)
    rows = {
        "users": [[eid("users", -1), -1, -(1 << 63), -1, 0, 0, 1],
                  [eid("users", 7), 7, 20, 0, 0, 1, 0]],
        "posts": [[eid("posts", 3), 3, 1, -100, -45, 0, reference, "", 0, 1, ""],
                  [eid("posts", 4), 4, 1, 0, 2, 0, eid("users", -1), 0, "", "", ""]],
    }
    refs = {"UserId": "users", "OwnerUserId": "users", "LastEditorUserId": "users",
            "PostId": "posts", "RelatedPostId": "posts", "ExcerptPostId": "posts"}
    metadata = {}
    for table, values in TABLES.items():
        columns = values.split()
        data = rows.get(table, [])
        (root / f"{table}.tsv").write_text("".join(
            "\t".join(map(str, row)) + "\n" for row in data))
        metadata[table] = {"columns": columns, "rows": len(data),
                           "references": {col: refs[col] for col in columns if col in refs}}
    (root / "tables.json").write_text(json.dumps(metadata))


def assert_values(target):
    lines = (target / "catalog.tsv").read_text().splitlines()
    columns = {line.split("\t")[0]: (str(i), line.split("\t")[1:])
               for i, line in enumerate(lines[1:])}

    def value(attr, entity):
        slot, (kind, width, low, high, _) = columns[attr]
        index = entity - int(low)
        bits = (target / f"{slot}.b").read_bytes()
        if index < 0 or entity > int(high) or not bits[index // 8] & (1 << (index % 8)):
            return None
        size = int(width)
        data = (target / f"{slot}.v").read_bytes()
        return int.from_bytes(data[index * size:(index + 1) * size], "little",
                              signed=kind == "l")

    post = eid("posts", 3)
    assert value(":users/Id", eid("users", -1)) == -1
    assert value(":users/Reputation", eid("users", -1)) == -(1 << 63)
    assert value(":posts/Score", post) == -45
    assert value(":posts/AnswerCount", post) is None
    assert value(":posts/AnswerCount", eid("posts", 4)) == 0
    assert value(":posts/OwnerUserId", post) == eid("users", 99)
    assert value(":users/Id", eid("users", 99)) is None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("converter", type=Path)
    parser.add_argument("jolt", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="stats-import-test-") as temporary:
        root = Path(temporary)
        prepared, target = root / "prepared", root / "good"
        fixture(prepared)

        def run(source, output):
            return subprocess.run(command(source, output), text=True, capture_output=True)

        def command(source, output):
            return [sys.executable, HERE / "import.py", source, output,
                    "--converter", args.converter]

        opened = run(prepared, target)
        assert opened.returncode == 0, opened.stderr
        counts = json.loads(opened.stdout)
        assert (counts["rows"], counts["facts"]) == (4, 27), counts
        assert counts["tables"]["tags"] == {"rows": 0, "facts": 0}, counts
        assert_values(target)
        catalog = (target / "catalog.tsv").read_bytes()
        refused = run(prepared, target)
        assert refused.returncode and "already exists" in refused.stderr
        assert (target / "catalog.tsv").read_bytes() == catalog

        accepted = (prepared / "posts.tsv").read_bytes()
        first, second = accepted.splitlines(keepends=True)
        for name, bad, expected in [
            ("duplicate", first + first, "Multiple facts in cardinality-one column"),
            ("wrong-eid", first.replace(str(eid("posts", 3)).encode(), b"22") + second,
             "does not encode the original Id"),
            ("wrong-ref-domain", first.replace(str(eid("users", 99)).encode(), b"7") + second,
             "reference is outside its target table"),
            ("range", first.replace(b"-45", b"-9223372036854775809") + second,
             "outside signed 64-bit range"),
            ("short-count", first, "expected 2 rows, got 1"),
            ("extra-count", accepted + first, "row count exceeds manifest"),
            ("fields", first + b"broken\n", "expected 11 fields"),
            ("truncated", accepted[:-1], "unterminated"),
        ]:
            source = root / name
            shutil.copytree(prepared, source)
            (source / "posts.tsv").write_bytes(bad)
            output = root / ("out-" + name)
            result = run(source, output)
            assert result.returncode and expected in result.stderr, result
            assert not output.exists(), output
        shared = root / "race"
        with subprocess.Popen(command(prepared, shared), text=True,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE) as one:
            two = run(prepared, shared)
            one.communicate()
            assert (one.returncode, two.returncode) in {(0, 1), (1, 0)}
        assert_values(shared)
        assert not list(root.glob(".stats-import-*")), list(root.iterdir())

        replay = subprocess.run(
            [args.jolt.resolve()], cwd=HERE.parent, text=True, capture_output=True,
            input='(load-file (System/getenv "STATS_TEST_CODE"))\n',
            env={**os.environ, "STATS_TEST_CODE": str(HERE / "test_import.clj"),
                 "STATS_TEST_SNAPSHOT": str(target)},
        )
        assert replay.returncode == 0 and "STATS-IMPORT-REOPEN-OK" in replay.stdout, replay
        print(replay.stdout.strip())
        print("STATS-IMPORT-OK", counts["rows"], counts["facts"], "eight malformed cases and concurrent publication")


if __name__ == "__main__":
    main()
