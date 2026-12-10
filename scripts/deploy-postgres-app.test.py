import json
import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("deploy-postgres-app.sh").resolve()
OLD = "1" * 40
NEW = "2" * 40
BASE = 'name: tring-pg\nservices:\n  db:\n    image: postgres:17\n  app:\n    image: tring-app:' + OLD[:12] + '\n'
FAKE = r'''#!/usr/bin/env python3
import json, os, pathlib, sys
name = pathlib.Path(sys.argv[0]).name
args = sys.argv[1:]
root = pathlib.Path(os.environ["TEST_ROOT"])
state = root / "state.json"
data = json.loads(state.read_text())
with (root/"calls.log").open("a") as f:
    f.write(name + " " + " ".join(args) + "\n")
def done(code=0):
    state.write_text(json.dumps(data))
    sys.exit(code)
if name in ("sleep", "flock"):
    done()
if name == "curl":
    url = args[-1]
    if "health" in url: print('{"status":"UP"}')
    elif "/ping" in url: print('{"status":"ok"}')
    elif "/holidays" in url: print('[]')
    else: print("401")
    done()
if name == "git":
    if "diff" in args and os.environ["SCENARIO"] == "schema": done(1)
    if "archive" in args:
        sys.stdout.buffer.write(bytes(10240))
    done()
if name != "docker":
    done(91)
if args[0] == "compose":
    if "ps" in args: print(("a" if args[-1]=="app" else "b")*12)
    elif "up" in args:
        body=(root/"compose.yaml").read_text()
        data["image"]="new" if "2"*40 in body else "old"
    elif "config" not in args: done(92)
    done()
if args[0] == "inspect":
    if args[-1] == "b"*12: print("healthy sha256:db")
    else:
        bad=os.environ["SCENARIO"]=="rollback" and data["image"]=="new"
        print(("unhealthy" if bad else "healthy") + " sha256:" + data["image"])
    done()
if args[0] == "port":
    done()
if args[:2] == ["image", "inspect"]:
    fmt, ref = args[-2:]
    if ".Id" in fmt: print("sha256:new")
    else: print(("1" if ref=="sha256:old" else "2")*40)
    done()
if args[0] == "build":
    done()
done(93)
'''


class DeployTest(unittest.TestCase):
    def run_case(self, scenario, *args):
        with tempfile.TemporaryDirectory() as path:
            root = pathlib.Path(path)
            mocked = root / "bin"
            mocked.mkdir()
            for tool in ("docker", "git", "curl", "sleep", "flock"):
                p = mocked / tool
                p.write_text(FAKE)
                p.chmod(0o755)
            (root / "state.json").write_text('{"image":"old"}')
            (root / "compose.yaml").write_text(BASE)
            (root / "app.env").touch()
            (root / "pg-admin.env").touch()
            env = dict(os.environ, TEST_ROOT=path, SCENARIO=scenario)
            env["PATH"] = f"{mocked}:{env['PATH']}"
            run = subprocess.run(
                ["bash", str(SCRIPT), *args], cwd=path, env=env,
                text=True, capture_output=True, timeout=30,
            )
            return (
                run, (root / "compose.yaml").read_text(), (root / "calls.log").read_text(),
                (root / ".app-deploy-pending").exists(),
            )

    def test_check_never_mutates_runtime_or_config(self):
        run, config, log, pending = self.run_case("pass", "--check")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(config, BASE)
        self.assertNotIn(" up ", log)
        self.assertNotIn(" build ", log)
        self.assertFalse(pending)

    def test_refuses_schema_change_before_build(self):
        run, config, log, pending = self.run_case("schema", "--apply", NEW)
        self.assertEqual(run.returncode, 1)
        self.assertIn("separate reviewed deployment", run.stderr)
        self.assertEqual(config, BASE)
        self.assertNotIn("docker build", log)
        self.assertFalse(pending)

    def test_only_replaces_app(self):
        run, config, log, pending = self.run_case("pass", "--apply", NEW)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(config, BASE.replace(OLD[:12], NEW))
        self.assertEqual(log.count("up -d --no-deps --no-build app"), 1)
        self.assertFalse(pending)

    def test_failed_candidate_restores_prior_app(self):
        run, config, log, pending = self.run_case("rollback", "--apply", NEW)
        self.assertEqual(run.returncode, 1)
        self.assertIn("Previous app restored and healthy", run.stderr)
        self.assertEqual(config, BASE)
        self.assertEqual(log.count("up -d --no-deps --no-build app"), 2)
        self.assertFalse(pending)


if __name__ == "__main__":
    unittest.main()
