#!/usr/bin/env python3
"""Run the original JVM control and sample its client and server processes."""
import subprocess
import sys
import time
from pathlib import Path


def runtime_processes(ancestor, script):
    result = subprocess.run(
        ["ps", "-ax", "-o", "pid=,ppid=,rss=,time=,command="],
        capture_output=True,
        text=True,
        check=True,
    )
    rows = {}
    for line in result.stdout.splitlines():
        pid, parent, rss, cpu, command = line.split(None, 4)
        rows[int(pid)] = (int(parent), rss, cpu, command)
    descendants = {ancestor}
    while True:
        current = descendants | {pid for pid, row in rows.items() if row[0] in descendants}
        if current == descendants:
            break
        descendants = current
    client = server = ("", "", "")
    for pid in descendants & rows.keys():
        _, rss, cpu, command = rows[pid]
        if "clojure.main" in command and script in command:
            client = (pid, rss, cpu)
        if "-m ycsb-bench.server" in command:
            server = (pid, rss, cpu)
    return client, server


def main(output, runner, revision):
    root = Path(output)
    root.mkdir()
    with (root / "jvm.log").open("w") as log, (root / "jvm-resources.tsv").open("w", buffering=1) as out:
        process = subprocess.Popen(
            ["/usr/bin/time", "-l", "clojure", "-M:jvm", runner,
             str(root / "jvm.edn"), revision],
            stdout=log,
            stderr=subprocess.STDOUT,
        )
        start = time.monotonic()
        out.write("elapsed_s\tclient_pid\tserver_pid\tclient_rss_kib\tserver_rss_kib\tclient_cpu\tserver_cpu\n")
        while process.poll() is None:
            client, server = runtime_processes(process.pid, runner)
            if client[0]:
                out.write("\t".join(map(str, [round(time.monotonic() - start, 3),
                                              client[0], server[0], client[1], server[1],
                                              client[2], server[2]])) + "\n")
            time.sleep(0.5)
    return process.wait()


if __name__ == "__main__":
    raise SystemExit(main(*sys.argv[1:]))
