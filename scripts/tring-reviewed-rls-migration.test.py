"""Fixture-only operator migration tests; never contact Docker or production."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("tring-reviewed-rls-migration.sh").resolve()
OLD, NEW, DB, IMAGE = "1" * 40, "2" * 40, "d" * 64, "sha256:"+"f"*64
FIXTURE = r'''#!/usr/bin/env python3
import json,os,pathlib,sys
root=pathlib.Path(os.environ["FIXTURE_ROOT"])
scenario=os.environ["FIXTURE_SCENARIO"]
name=pathlib.Path(sys.argv[0]).name
args=sys.argv[1:]
state=root/"state.json"
with (root/"calls").open("a") as log:log.write(name+" "+" ".join(args)+"\n")
def finish(code=0):sys.exit(code)
if name=="id":print(0);finish()
if name=="date":print("20261229T070000Z");finish()
if name=="openssl":print("7"*64);finish()
if name=="gpg":
    if "--decrypt" in args:sys.stdout.buffer.write(pathlib.Path(args[-1]).read_bytes())
    else:pathlib.Path(args[args.index("-o")+1]).write_bytes(sys.stdin.buffer.read())
    finish()
if name=="docker":
    if args[0]=="compose":print("a"*64);finish()
    if args[0]=="exec" and "sh" in args:finish()
    if args[:2]==["image","inspect"]:print("sha256:"+"f"*64 if ".Id" in args[-2] else "2"*40);finish()
    if args[:2]==["network","inspect"]:print("d"*64);finish()
    if args[0]=="inspect":print(json.dumps(["db"]));finish()
    if args[0]=="run":
        d=json.loads(state.read_text())
        d["migration_calls"]+=1
        assert "TRING_DB_URL=jdbc:postgresql://db:5432/tring" in args and "sha256:"+"f"*64 in args
        if scenario!="migration-fail":d["version"]=14
        temporary=state.with_name("state."+str(os.getpid())+".tmp")
        temporary.write_text(json.dumps(d));os.replace(temporary,state)
        finish(1 if scenario=="migration-fail" else 0)
    if "psql" in args:
        d=json.loads(state.read_text())
        sql=args[-1]
        if "SELECT version FROM" in sql:print(d["version"])
        elif "SELECT current_database()" in sql:print("tring")
        elif "count(*) FROM public.dday" in sql:print(0)
        elif "count(*) FROM pg_roles" in sql:print(2)
        else:print("t")
        finish()
    if "pg_dump" in args:
        if scenario=="backup-fail":finish(1)
        sys.stdout.buffer.write(b"synthetic archive");finish()
    if "pg_dumpall" in args:sys.stdout.buffer.write(b"synthetic roles");finish()
    if "pg_restore" in args:sys.stdin.buffer.read();finish()
finish(99)
'''


@unittest.skipUnless(os.name == "posix", "The production helper uses Linux flock, /proc, and GNU utilities")
class ReviewedMigrationTest(unittest.TestCase):
    def run_case(self, scenario, lock=True):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            bin_dir=root/"bin";bin_dir.mkdir()
            for name in ("id","date","openssl","gpg","docker"):
                entry=bin_dir/name;entry.write_text(FIXTURE);entry.chmod(0o755)
            approved=root/"approved";approved.mkdir()
            validator=root/"validator.py";validator.write_text("pass\n")
            # Redirect only fixed root-owned installation paths in a disposable script copy.
            source=SCRIPT.read_text().replace("/etc/tring-deploy-approved",str(approved))
            source=source.replace("/usr/local/libexec/tring-validate-reviewed-rls-plan",str(validator))
            helper=root/"helper.sh";helper.write_text(source)
            backup=root/"backup";backup.mkdir(mode=0o700)
            keys=root/"keys";keys.mkdir(mode=0o700)
            preflight=backup/"rls-preflight-20261229T070000Z-abcdef123456";preflight.mkdir()
            (preflight/"tring.dump.gpg").write_bytes(b"previous synthetic restored archive")
            (preflight/"aggregate.sha256").write_text("a"*64+"\n")
            evidence=dict(backup_id=preflight.name,archive_sha256=hashlib.sha256((preflight/"tring.dump.gpg").read_bytes()).hexdigest(),aggregate_sha256="a"*64)
            if scenario=="modified-archive":evidence["archive_sha256"]="0"*64
            plan=approved/(NEW+".json");plan.write_text(json.dumps(dict(restore_evidence=evidence)))
            (root/"ACTIVE_RELEASE").write_text("blue "+OLD+"\n")
            (root/"DEPLOYED_SHA").write_text(OLD+"\n")
            for name in ("compose.yaml","app.env","pg-admin.env","migration.env"):(root/name).touch(mode=0o600)
            (root/"state.json").write_text(json.dumps(dict(version=12,migration_calls=0)))
            env=dict(os.environ,PATH=str(bin_dir)+os.pathsep+os.environ["PATH"],FIXTURE_ROOT=temp,FIXTURE_SCENARIO=scenario,
                     TRING_DEPLOY_MIGRATION_ENV=str(root/"migration.env"),TRING_DEPLOY_BACKUP_DIR=str(backup),
                     TRING_DEPLOY_BACKUP_KEY_DIR=str(keys))
            cmd=["bash",str(helper),"blue",OLD,NEW,OLD,DB,IMAGE,str(root)]
            if lock:cmd=["bash","-c",'exec 9>.app-deploy.lock; flock -n 9; exec "$@"',"fixture"]+cmd
            res=subprocess.run(cmd,cwd=root,env=env,capture_output=True,text=True,timeout=30)
            return res,json.loads((root/"state.json").read_text()),plan.exists(),(approved/(NEW+".used.json")).exists(),(root/".app-deploy-pending").exists(),len(list(backup.glob("*/INCOMPLETE")))

    def test_success_consumes_once_and_leaves_pending_for_parent(self):
        result,state,approval,used,pending,incomplete=self.run_case("ok")
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertEqual(state,dict(version=14,migration_calls=1))
        self.assertFalse(approval);self.assertTrue(used);self.assertTrue(pending);self.assertEqual(incomplete,0)

    def test_backup_failure_never_consumes_or_migrates(self):
        result,state,approval,used,pending,incomplete=self.run_case("backup-fail")
        self.assertNotEqual(result.returncode,0)
        self.assertEqual(state["migration_calls"],0)
        self.assertTrue(approval);self.assertFalse(used);self.assertFalse(pending);self.assertEqual(incomplete,1)

    def test_migration_failure_keeps_consumed_manifest_and_pending(self):
        result,state,approval,used,pending,_=self.run_case("migration-fail")
        self.assertNotEqual(result.returncode,0)
        self.assertEqual(state["migration_calls"],1)
        self.assertFalse(approval);self.assertTrue(used);self.assertTrue(pending)

    def test_modified_backup_or_missing_lock_denies_before_mutation(self):
        for scenario,lock in [("modified-archive",True),("ok",False)]:
            with self.subTest(scenario=scenario,lock=lock):
                result,state,approval,used,pending,_=self.run_case(scenario,lock)
                self.assertNotEqual(result.returncode,0)
                self.assertEqual(state["migration_calls"],0)
                self.assertTrue(approval);self.assertFalse(used);self.assertFalse(pending)

    def test_ci_ssh_gate_does_not_expose_reviewed_mode(self):
        for file in ("tring-deploy-gate.sh","tring-deploy-runner.sh"):
            self.assertNotIn("--apply-reviewed-rls",SCRIPT.with_name(file).read_text())


if __name__ == "__main__":
    unittest.main()
