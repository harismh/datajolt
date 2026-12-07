#!/usr/bin/env python3
"""Run the bounded original mixed-write experiment on both pinned engines."""
import json
import os
from pathlib import Path
import subprocess
import sys

repo, out, original, jolt, dlmdb, jvm_cp = (Path(x).resolve() for x in sys.argv[1:7])
requests = int(sys.argv[7])
assert 1 <= requests <= 4096
sys.path.insert(0, str(repo / "benchmarks/jolt/full"))
from oracle import java_command, classpath_for

assert subprocess.check_output(["git", "-C", str(original), "rev-parse", "HEAD"], text=True).strip() == "fc56446e29e0384e4ce5e373c29b6c524c263255"
out.mkdir()
frozen = out / "frozen"
frozen.mkdir()
with (out / "src.tar").open("wb") as archive:
    subprocess.run(["git", "-C", str(repo), "archive", "bd49ca67be48f02ead76cfd67bdf131074da5148",
                    "src", "benchmarks/write-bench"], stdout=archive, check=True)
subprocess.run(["tar", "-xf", str(out / "src.tar"), "-C", str(frozen)], check=True)
(frozen / "deps.edn").write_text('{:paths ["src" "benchmarks/write-bench/src"]}')
profile = repo / "benchmarks/jolt/parity/performance/transactions/group-profile.clj"


def replay(runtime):
    output = out / runtime
    output.mkdir()
    cwd = frozen if runtime == "jolt" else original
    if runtime == "jolt":
        command = [str(jolt), "repl"]
    else:
        cp = str(original / "benchmarks/write-bench/src") + ":" + classpath_for(original, original, jvm_cp)
        command = java_command(cp, heap="4g", processors=4) + ["clojure.main"]
        if "JAVA_HOME" in os.environ:
            command[0] = str(Path(os.environ["JAVA_HOME"]) / "bin/java")
    forms = [f"(load-file {json.dumps(str(profile))})",
             f"(strict-group-profile/run! :{runtime} {json.dumps(str(output))} {requests} [:kv :datalog])",
             "(shutdown-agents)"]
    with (output / "process.log").open("w") as log:
        subprocess.run(["/usr/bin/time", "-l", *command], cwd=cwd,
                       check=True, text=True, input="\n".join(forms) + "\n",
                       stdout=log, stderr=subprocess.STDOUT,
                       env=dict(os.environ, DATALEVIN_DLMDB_LIBRARY=str(dlmdb)))
    assert len((output / "results.ednl").read_text().splitlines()) == 12, runtime


for runtime in ("jolt", "jvm"):
    replay(runtime)
assert (out / "jolt/expected.edn").read_bytes() == (out / "jvm/expected.edn").read_bytes()
print("STRICT-GROUP-REPLAY-EXACT", requests, "24 paired scope checks")
