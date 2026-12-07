#!/usr/bin/env python3
"""Profile exact original DataScript query bodies on two pinned runtimes."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import hashlib
import json
import os
import subprocess
import sys


repo, run, original, jolt, dlmdb, jvm_cp, people = map(Path, sys.argv[1:])
sys.path.insert(0, str(repo / "benchmarks/jolt/full"))
from oracle import java_command, classpath_for

assert hashlib.sha256(people.read_bytes()).hexdigest() == "ee9e3e3a2cd560d8095991ae3b18b837b893454a6ec1019d33e289ef06fb7b11"
assert subprocess.check_output(["git", "-C", str(original), "rev-parse", "HEAD"], text=True).strip() == "fc56446e29e0384e4ce5e373c29b6c524c263255"
run.mkdir()
frozen = run / "frozen"
frozen.mkdir()
with (run / "archive.tar").open("wb") as archive:
    subprocess.run(["git", "-C", str(repo), "archive", "601803481316f33430ee5fb7cf2cafc2705ba26c",
                    "src", "benchmarks/datascript-bench"], stdout=archive, check=True)
subprocess.run(["tar", "-xf", str(run / "archive.tar"), "-C", str(frozen)], check=True)
(frozen / "deps.edn").write_text('{:paths ["src" "benchmarks/datascript-bench/src"]}')
profile = (repo / "benchmarks/jolt/parity/performance/datascript/read-profile.clj").resolve()
source_dir = "benchmarks/datascript-bench/src/datalevin_bench"


def replay(runtime):
    cwd = frozen if runtime == "jolt" else original
    if runtime == "jolt":
        command = [str(jolt), "repl"]
    else:
        cp = str(original / "benchmarks/datascript-bench/src") + ":" + classpath_for(original, original, jvm_cp)
        command = java_command(cp, heap="4g", processors=4) + ["clojure.main"]
        if "JAVA_HOME" in os.environ:
            command[0] = str(Path(os.environ["JAVA_HOME"]) / "bin/java")
    source = next(cwd / source_dir / name for name in ("datalevin.cljc", "datalevin.clj")
                  if (cwd / source_dir / name).exists())
    args = " ".join(json.dumps(str(p.resolve()))
                    for p in (source, people, run / f"{runtime}.ednl", run / f"{runtime}-answers.ednl"))
    forms = [f"(load-file {json.dumps(str(profile))})",
             f"(datascript-read-profile/profile! :{runtime} {args})", "(shutdown-agents)"]
    with (run / f"{runtime}.log").open("w") as log:
        subprocess.run(["/usr/bin/time", "-l", *command], cwd=cwd, check=True,
                       input="\n".join(forms) + "\n", text=True,
                       env=dict(os.environ, DATALEVIN_DLMDB_LIBRARY=str(dlmdb)),
                       stdout=log, stderr=subprocess.STDOUT)
    assert len((run / f"{runtime}.ednl").read_text().splitlines()) == 9, runtime
    assert (run / f"{runtime}-answers.ednl").read_bytes().count(b"\n") == 8, runtime


with ThreadPoolExecutor(2) as threads:
    list(threads.map(replay, ("jolt", "jvm")))
actual = (run / "jolt-answers.ednl").read_bytes()
assert actual == (run / "jvm-answers.ednl").read_bytes()
print("DATASCRIPT-PROFILE-EXACT", 8, hashlib.sha256(actual).hexdigest())
