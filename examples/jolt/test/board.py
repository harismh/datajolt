"""Exercise failed dispatch and replacement ownership in a private board copy."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[3]

def exercise(body, expected_state):
    with tempfile.TemporaryDirectory(prefix="jolt-board-test-") as tmp:
        root = Path(tmp)
        project = root / "examples/jolt"
        project.mkdir(parents=True)
        (root / "script").mkdir()
        command = root / "script/jolt-board"
        shutil.copy2(ROOT / "script/jolt-board", command)
        evidence = project / "test.edn"
        evidence.write_text("{}")
        board = project / "board.json"
        board.write_text(json.dumps({"models": {"sol": "gpt-6.2-sol"}, "cards": [
            {"id": "CHECK", "role": "sol", "title": "test", "state": "ready",
             "paths": ["examples/jolt/test.edn"], "accept": "test"}]}))
        launcher = root / "codex"
        launcher.write_text("#!/bin/sh\nset -eu\n" + body + "\nexit 17\n")
        launcher.chmod(0o755)
        env = dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"])
        p = subprocess.run([command, "dispatch", "sol"], cwd=root, env=env, capture_output=True)
        assert p.returncode == 17, (p.returncode, p.stderr)
        assert json.loads(board.read_text())["cards"][0]["state"] == expected_state

exercise("true", "ready")
exercise("script/jolt-board complete CHECK sol --path examples/jolt/test.edn --check fixture --result pass", "review")
exercise("script/jolt-board release CHECK sol\nscript/jolt-board claim CHECK sol", "active")
print("dispatch exit recovery, submitted work and replacement claim passed")

# A durable backlog is inert until queued, and only accepted dependencies unlock it.
with tempfile.TemporaryDirectory(prefix="jolt-board-deps-") as tmp:
    root = Path(tmp)
    (root / "script").mkdir()
    command = root / "script/jolt-board"
    shutil.copy2(ROOT / "script/jolt-board", command)
    project = root / "examples/jolt"
    project.mkdir(parents=True)
    (project / "board.json").write_text(json.dumps({"models": {"sol": "gpt-6.2-sol"}, "cards": [
        {"id": "A", "role": "sol", "state": "review", "title": "first"},
        {"id": "B", "role": "sol", "state": "backlog", "requires": ["A"], "title": "second"}]}))
    def board(*args):
        return subprocess.check_output([command, *args], cwd=root, text=True).strip()
    assert not board("ready")
    board("queue", "B")
    assert not board("ready")
    board("accept", "A", "--check", "independent fixture passed")
    assert board("ready").split()[0] == "B"
print("backlog and dependency acceptance gates passed")
