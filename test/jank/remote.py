"""Run the real jank client and loopback server in separate processes."""
from pathlib import Path
import re
import selectors
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]


def main():
    with tempfile.TemporaryDirectory(prefix="datajolt-loopback-") as work:
        tmp = Path(work)
        auth = tmp / "users.edn"
        auth.touch(mode=0o600)
        auth.write_text('''{"writer" {:password "p@ss"
                           :stores {"people" {:type :datalog :allow #{:read :write}}
                                    "counts" {:type :kv :allow #{:read :write}}}}
                 "reader" {:password "view"
                           :stores {"people" {:type :datalog :allow #{:read}}}}}''')
        server = subprocess.Popen(
            ["script/jank", "run-main", "datalevin.server", "--", tmp / "data", "0", auth],
            cwd=ROOT, stdout=subprocess.PIPE, text=True)
        try:
            with selectors.DefaultSelector() as selector:
                selector.register(server.stdout, selectors.EVENT_READ)
                if not selector.select(timeout=180):
                    raise TimeoutError("Loopback server did not start")
                greeting = server.stdout.readline().strip()
            match = re.fullmatch(r"JANK-REMOTE 1 (\d+)", greeting)
            if not match:
                raise RuntimeError(f"Unexpected loopback greeting {greeting!r}")
            subprocess.run(["script/jank", "run", "test/jank/remote.jank", "--", match[1]],
                           cwd=ROOT, check=True, timeout=240)
        finally:
            if server.poll() is None:
                server.terminate()
                try:
                    server.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait()


if __name__ == "__main__":
    main()
