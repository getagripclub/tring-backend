"""Exercise the deployment entry point with fake Docker/Git/HTTP; never touch production."""
import json
import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("deploy-oci-release.sh").resolve()
OLD, NEW, DB = "1"*40, "2"*40, "d"*64
V11 = "aad84a1b1cb28bd56b4c479819c5f5ba09d5cb9a"
BASE = """name: tring-pg
services:
  db:
    image: postgres:17
  app:
    mem_limit: 1g
    image: tring-app:old
  probe:
    image: tring-app:do-not-change
"""
FAKE = r'''#!/usr/bin/env python3
import io, json, os, pathlib, sys, tarfile
name = pathlib.Path(sys.argv[0]).name
args = sys.argv[1:]
root = pathlib.Path(os.environ["TEST_ROOT"])
scenario = os.environ["SCENARIO"]
state = root / "state.json"
data = json.loads(state.read_text())
with (root/"calls.log").open("a") as f:
    f.write(name + " " + " ".join(args) + "\n")
def done(code=0):
    tmp=state.with_name(f"state.{os.getpid()}.tmp")
    tmp.write_text(json.dumps(data)); os.replace(tmp,state)
    sys.exit(code)
if name in ("sleep", "flock"):
    done(1 if name=="flock" and scenario=="lock" else 0)
if name == "curl":
    url=args[-1]
    if "health" in url: print('{"status":"UP"}')
    elif "/ping" in url: print('{"status":"ok"}')
    elif "/holidays" in url: print('[]')
    else: print("401")
    done()
if name == "openssl":
    print("fixture-key")
    done()
if name == "gpg":
    if "--decrypt" in args:
        sys.stdout.buffer.write(pathlib.Path(args[-1]).read_bytes())
    else:
        pathlib.Path(args[args.index("-o")+1]).write_bytes(sys.stdin.buffer.read())
    done()
if name == "git":
    if "rev-parse" in args: print("3"*40 if scenario=="superseded" else "2"*40)
    if "diff" in args:
        if scenario=="schema": done(1)
        if scenario.startswith("migration-") and args[-1].endswith("provision-refresh-token-cron.sql"): done(1)
    if "archive" in args:
        if scenario.startswith("migration-") and scenario!="migration-hash":
            with tarfile.open(fileobj=sys.stdout.buffer,mode="w|") as t:
                for p in ("src/main/resources/db/migration/V12__inactive_device_retention.sql","scripts/provision-refresh-token-cron.sql"):
                    t.add(pathlib.Path(os.environ["REPO_ROOT"])/p,arcname=p)
        else: sys.stdout.buffer.write(bytes(10240))
    done()
if name != "docker": done(91)
if args[0]=="compose":
    if "ps" in args: print("a"*64 if args[-1]=="app" else "d"*64)
    elif "up" in args:
        body=(root/"compose.yaml").read_text()
        data["image"]="new" if "2"*40 in body else "old"
    elif "config" not in args: done(92)
    done()
if args[0]=="inspect":
    if args[-1]=="d"*64: print("healthy sha256:db")
    else:
        bad=scenario in ("rollback","migration-rollback") and data["image"]=="new"
        print(("unhealthy" if bad else "healthy")+" sha256:"+data["image"])
    done()
if args[0]=="port":
    if scenario=="published": print("5432/tcp -> 0.0.0.0:5432")
    done()
if args[:2]==["image","inspect"]:
    if ".Id" in args[-2]: print("sha256:old" if "v11" in args[-1] else "sha256:new")
    elif args[-1]=="sha256:new": print("2"*40)
    elif scenario=="marker-mismatch": print("3"*40)
    else: print((root/"DEPLOYED_SHA").read_text().strip())
    done()
if args[0]=="build": done()
if args[0]=="run":
    if scenario=="migration-fail": done(1)
    data["db_version"]=12
    done()
if args[0]=="exec":
    if "pg_dump" in args or "pg_dumpall" in args: print("fixture database backup")
    elif "pg_restore" in args: sys.stdin.buffer.read()
    elif "psql" in args:
        if "SELECT version FROM" in args[-1]: print(data.get("db_version",11))
        elif "cron.alter_job" in args[-1]: data["cron"]=False
        elif "SELECT count(*) FROM cron.job" in args[-1]: print(1 if data.get("cron") else 0)
        elif "-i" in args: sys.stdin.buffer.read(); data["cron"]=True
    done()
done(93)
'''

class DeployTests(unittest.TestCase):
    def run_case(self, scenario, *args):
        with tempfile.TemporaryDirectory() as path:
            root=pathlib.Path(path)
            mocked=root/"bin"
            mocked.mkdir()
            for tool in ("docker", "git", "curl", "sleep", "flock", "gpg", "openssl"):
                file=mocked/tool
                file.write_text(FAKE)
                file.chmod(0o755)
            (root/"state.json").write_text('{"image":"old"}')
            (root/"compose.yaml").write_text(BASE)
            (root/"app.env").touch()
            (root/"pg-admin.env").touch()
            (root/"DEPLOYED_SHA").write_text((V11 if scenario.startswith("migration-") else OLD)+"\n")
            if scenario=="pending": (root/".app-deploy-pending").touch()
            (root/"backups").mkdir()
            (root/"backup-keys").mkdir()
            (root/"migration.env").touch()
            env=dict(os.environ, TEST_ROOT=path, SCENARIO=scenario, REPO_ROOT=str(SCRIPT.parent.parent),
                     TRING_DEPLOY_BACKUP_DIR=str(root/"backups"), TRING_DEPLOY_BACKUP_KEY_DIR=str(root/"backup-keys"),
                     TRING_DEPLOY_MIGRATION_ENV=str(root/"migration.env"))
            env["PATH"]=f"{mocked}:{env['PATH']}"
            result=subprocess.run(["bash", str(SCRIPT), *args], cwd=path, env=env, text=True, capture_output=True, timeout=30)
            return result, (root/"compose.yaml").read_text(), (root/"calls.log").read_text(), (root/".app-deploy-pending").exists(), (root/"DEPLOYED_SHA").read_text().strip()

    def test_check_is_read_only(self):
        r,config,log,pending,rev=self.run_case("pass","--check")
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertEqual(config,BASE)
        self.assertNotIn(" build ",log)
        self.assertNotIn(" up ",log)
        self.assertFalse(pending)

    def test_same_sha_is_idempotent(self):
        r,config,log,pending,rev=self.run_case("pass","--apply",OLD)
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertNotIn("docker build",log)
        self.assertEqual(rev,OLD)

    def test_latest_main_only(self):
        r,config,log,pending,rev=self.run_case("superseded","--apply",NEW)
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertIn("Superseded",r.stdout)
        self.assertNotIn("docker build",log)
        self.assertEqual(rev,OLD)

    def test_app_only_deploy_keeps_database_probe_and_limits(self):
        r,config,log,pending,rev=self.run_case("pass","--apply",NEW)
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertEqual(config,BASE.replace("tring-app:old","tring-app:"+NEW))
        self.assertEqual(log.count("up -d --no-deps --no-build app"),1)
        self.assertNotIn("docker exec",log)
        self.assertFalse(pending)
        self.assertEqual(rev,NEW)

    def test_failed_app_restores_previous_image(self):
        r,config,log,pending,rev=self.run_case("rollback","--apply",NEW)
        self.assertNotEqual(r.returncode,0,r.stderr)
        self.assertIn("Previous app restored and healthy",r.stderr)
        self.assertEqual(config,BASE)
        self.assertEqual(log.count("up -d --no-deps --no-build app"),2)
        self.assertFalse(pending)
        self.assertEqual(rev,OLD)

    def test_reviewed_migration_backup_then_migrate_then_app_then_cron(self):
        r,config,log,pending,rev=self.run_case("migration-success","--apply",NEW)
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertIn("Encrypted migration backup verified",r.stdout)
        self.assertLess(log.index("pg_dump "),log.index("pg_restore "))
        self.assertLess(log.index("pg_restore "),log.index("docker run --rm"))
        self.assertLess(log.index("docker run --rm"),log.index("up -d --no-deps --no-build app"))
        self.assertLess(log.index("up -d --no-deps --no-build app"),log.index("SELECT count(*) FROM cron.job"))
        self.assertFalse(pending)
        self.assertEqual(rev,NEW)

    def test_migration_failure_keeps_previous_app_and_pending_marker(self):
        r,config,log,pending,rev=self.run_case("migration-fail","--apply",NEW)
        self.assertNotEqual(r.returncode,0,r.stderr)
        self.assertNotIn("up -d",log)
        self.assertTrue(pending)
        self.assertEqual(config,BASE)
        self.assertEqual(rev,V11)

    def test_failed_app_after_migration_rolls_back_app_and_disables_new_cron(self):
        r,config,log,pending,rev=self.run_case("migration-rollback","--apply",NEW)
        self.assertNotEqual(r.returncode,0,r.stderr)
        self.assertIn("Previous app restored and healthy",r.stderr)
        self.assertIn("cron.alter_job",log)
        self.assertTrue(pending)
        self.assertEqual(config,BASE)
        self.assertEqual(rev,V11)

    def test_fail_closed_before_build(self):
        for scenario in ("schema","published","marker-mismatch","lock","pending","migration-hash"):
            with self.subTest(scenario=scenario):
                if scenario in ("lock","pending"):
                    # No remote tool may run except metadata before the host guard.
                    pass
                r,config,log,pending,rev=self.run_case(scenario,"--apply",NEW)
                self.assertNotEqual(r.returncode,0,r.stderr)
                self.assertNotIn("docker build",log)
                self.assertNotIn(" up ",log)
                self.assertEqual(config,BASE)

if __name__ == "__main__":
    unittest.main()
