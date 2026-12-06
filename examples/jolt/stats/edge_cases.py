"""Differential checks for the STATS count operator on constructed joins."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "full"))
from oracle import classpath_for, java_command

NAMES = ["badges", "comments", "postHistory", "postLinks", "posts", "tags", "users", "votes"]


def eid(name, key):
    return ((NAMES.index(name) + 1) << 32) + (1 << 31) + key


def prepared(path, n):
    path.mkdir()
    meta, tx, schema = {}, [], []
    for table in NAMES:
        columns = ["Id"]
        data = []
        refs = {}
        if table in ("badges", "votes", "postHistory", "comments"):
            columns.append("UserId")
            refs["UserId"] = "users"
            extra = {"votes": "VoteTypeId", "comments": "Score"}.get(table)
            if extra:
                columns.extend([extra, "PostId"])
                refs["PostId"] = "posts"
            for i in range(1, n + 3):
                # Many rows share a dangling key, one matches the existing user,
                # and one row has no foreign key.
                owner = 99 if i <= n else 7 if i == n + 1 else None
                fields = [i, eid("users", owner) if owner else None]
                if extra:
                    fields.append((-1 if table == "votes" else 0) if i == 1 else None)
                    fields.append(eid("posts", i % 2))
                data.append(fields)
        elif table == "users":
            data.append([7])
        lines = []
        for row in data:
            entity = eid(table, row[0])
            lines.append("\t".join("" if v is None else str(v) for v in [entity, *row]))
            tx.extend(f"[:db/add {entity} :{table}/{k} {v}]" for k, v in zip(columns, row) if v is not None)
        for k in columns:
            typ = "ref" if k in refs else "long"
            schema.append(f":{table}/{k} {{:db/valueType :db.type/{typ}}}")
        meta[table] = {"columns": columns, "rows": len(data), "references": refs}
        (path / f"{table}.tsv").write_text("".join(line + "\n" for line in lines))
    (path / "tables.json").write_text(json.dumps(meta))
    (path / "tx.edn").write_text("{:schema {" + " ".join(schema) + "} :tx [" + " ".join(tx) + "]}")


def repl(command, code, env, cwd, marker):
    result = subprocess.run(command, cwd=cwd, env=env, input=f'(load-file "{code}")\n',
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=120)
    print(result.stdout, end="")
    if result.returncode or marker not in result.stdout:
        raise SystemExit("Missing " + marker)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--upstream", required=True, type=Path)
    p.add_argument("--jvm-cp", required=True, type=Path)
    p.add_argument("--converter", required=True, type=Path)
    p.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    args = p.parse_args()
    upstream = args.upstream.resolve()
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True, cwd=upstream).strip()
    if sha != "fc56446e29e0384e4ce5e373c29b6c524c263255":
        p.error("Use the pinned original JVM checkout.")
    cp = classpath_for(upstream, upstream, args.jvm_cp)
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        env = {**os.environ, "STATS_EDGE_CASES": str(HERE / "edge_cases.clj")}
        for n in (3, 216):
            inputs = root / f"input-{n}"
            snapshot = root / f"snapshot-{n}"
            prepared(inputs, n)
            subprocess.run([sys.executable, str(HERE / "import.py"), str(inputs), str(snapshot),
                            "--converter", str(args.converter.resolve())], check=True)
            if n == 3:
                repl([*java_command(cp, heap="600m", processors=2), "clojure.main"], HERE / "edge_jvm.clj",
                     {**env, "STATS_EDGE_JVM": str(root / "jvm"), "STATS_EDGE_TX": str(inputs / "tx.edn")},
                     upstream, "STATS-EDGE-JVM-PASSED")
            repl([args.jolt, "repl"], HERE / "edge_jolt.clj",
                 {**env, "STATS_EDGE_N": str(n), "STATS_EDGE_SNAPSHOT": str(snapshot)},
                 HERE.parent, f"STATS-EDGE-JOLT-PASSED {n}")


if __name__ == "__main__":
    main()
