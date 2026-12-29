"""Fixture-only compatible migration tests; never contact Docker or production."""
import hashlib
import hmac
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("tring-compatible-migration.sh").resolve()
DB = "d" * 64
CANDIDATE = "sha256:" + "c" * 64
MIGRATOR = "sha256:" + "f" * 64
TOOLING = "3" * 40
JWT = "synthetic-jwt-only-" + "z" * 32
AES = "1:" + "a" * 64
HMAC_KEY = "b" * 64
PASSWORD = "synthetic-migration-password"
RUNTIME_PASSWORD = "synthetic-runtime-password"
URL = "jdbc:postgresql://db:5432/tring"
FIXTURE = r'''#!/usr/bin/env python3
import hashlib,hmac,json,os,pathlib,sys
root=pathlib.Path(os.environ["FIXTURE_ROOT"])
scenario=os.environ["FIXTURE_SCENARIO"]
name=pathlib.Path(sys.argv[0]).name
args=sys.argv[1:]
state=root/"state.json"
s=json.loads(state.read_text())
with (root/"calls").open("a") as log:log.write(name+" "+" ".join(args)+"\n")
def finish(code=0):sys.exit(code)
if name=="date":print("20261229T070000Z");finish()
if name=="openssl":print("7"*64);finish()
if name=="gpg":
    if "--decrypt" in args:sys.stdout.buffer.write(pathlib.Path(args[-1]).read_bytes())
    else:pathlib.Path(args[args.index("-o")+1]).write_bytes(sys.stdin.buffer.read())
    finish()
if name=="docker":
    env=dict(line.split("=",1) for line in (root/"app.env").read_text().splitlines() if "=" in line)
    env.update(TRING_DB_USER="tring_app",TRING_DB_URL="jdbc:postgresql://db:5432/tring",TRING_DB_PASSWORD="synthetic-runtime-password")
    if scenario in ("java-heap","java-property","java-agent","java-injection","java-mismatch"):
        env["JAVA_TOOL_OPTIONS"]={"java-heap":"-Xmx512m","java-property":"-Dtring.crypto.keyring=invalid","java-agent":"-javaagent:/fixture.jar","java-injection":"-Xmx512m -Dfoo=bar","java-mismatch":"-Xmx512m"}[scenario]
    if args[0]=="compose":
        if "config" in args:
            if scenario=="compose-override":env["JWT_SECRET"]="another-secret"
            if scenario=="java-override":env["JAVA_TOOL_OPTIONS"]="-Dtring.crypto.keyring=invalid"
            if scenario=="java-mismatch":env["JAVA_TOOL_OPTIONS"]="-Xmx768m"
            print(json.dumps({"services":{svc:{"environment":env} for svc in ("app","app-green")}}))
        else:print("d"*64 if args[-1]=="db" else "a"*64)
        finish()
    if args[0]=="port":finish()
    if args[:2]==["image","inspect"]:
        ref=args[-1]
        if ".Id" in args[-2]:
            print(("sha256:"+"e"*64 if scenario=="bad-pin" else s["migrator"]) if ref==s["migrator"] else s["candidate"])
        else:print(s["tooling"] if ref==s["migrator"] else s["target"])
        finish()
    if args[:2]==["network","inspect"]:print("d"*64);finish()
    if args[0]=="inspect":
        if ".Config.Env" in args[-2]:
            if s["from"]<17:env.pop("TRING_TAG_NAME_INDEX_KEY",None)
            if scenario=="active-key-mismatch":env["JWT_SECRET"]="another-secret"
            print(json.dumps([k+"="+v for k,v in env.items()]))
        elif ".State.Health.Status" in args[-2]:print("healthy")
        else:print(json.dumps(["db"]))
        finish()
    if args[0]=="run":
        s["migration_calls"]+=1
        assert (root/".app-deploy-pending").exists()
        assert "TRING_DB_URL=jdbc:postgresql://db:5432/tring" in args and s["migrator"] in args and s["candidate"] not in args
        assert args[-4:]==["--migrate-reviewed-sql","/reviewed-migrations",str(s["from"]),str(s["to"])]
        assert "--read-only" in args and "--pull" in args and args[args.index("--pull")+1]=="never"
        assert args[args.index("--env-file")+1]==str(root/"migration.env")
        mount=args[args.index("--mount")+1]
        assert mount.endswith(",target=/reviewed-migrations,readonly")
        path=pathlib.Path(mount.removeprefix("type=bind,source=").split(",target=")[0])
        assert all(p.name.endswith(".sql") and p.stat().st_mode&0o222==0 for p in path.iterdir())
        assert (path/"V17__tags.sql").read_text()=="SELECT 17;\n"
        if scenario!="migration-fail":s["version"]=s["to"]
        state.write_text(json.dumps(s))
        finish(1 if scenario=="migration-fail" else 0)
    if "psql" in args:
        sql=args[-1]
        if "SELECT version FROM" in sql:print(s["version"])
        elif "SELECT current_database()" in sql:print("tring")
        elif "WHERE NOT success" in sql:print(1 if scenario=="failed-history" else 0)
        elif "count(*) FROM pg_roles" in sql:print(2)
        elif "SELECT encode(key_marker" in sql:
            marker=hmac.new(bytes.fromhex("b"*64),b"tring:dday-tag:name-index:key-check:v1\0",hashlib.sha256).hexdigest()
            print("a"*64 if scenario=="wrong-marker" else marker)
        elif "jsonb_object_agg(k,v)" in sql:
            metadata={"old":["owner","rls","acl"]}
            if s["migration_calls"]:
                metadata["new"]=["new-table"]
                if scenario=="metadata-change":metadata["old"]=["other-owner"]
            print(json.dumps(metadata))
        else:print("t")
        finish()
    if "pg_dump" in args:
        if scenario=="backup-fail":finish(1)
        sys.stdout.buffer.write(b"synthetic archive");finish()
    if "pg_dumpall" in args:sys.stdout.buffer.write(b"synthetic roles");finish()
    if "pg_restore" in args:sys.stdin.buffer.read();finish()
finish(99)
'''


@unittest.skipUnless(os.name == "posix", "The production helper uses Linux flock and /proc")
class CompatibleMigrationTest(unittest.TestCase):
    def run_case(self, scenario, lock=True, from_version=14, to_version=17):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            bin_dir = root/"bin"; bin_dir.mkdir()
            for name in ("date", "openssl", "gpg", "docker"):
                entry = bin_dir/name; entry.write_text(FIXTURE); entry.chmod(0o755)
            repo = root/"repo"; repo.mkdir()
            def git(*args):
                return subprocess.check_output(["git", "-C", str(repo), *args], text=True,
                                               stderr=subprocess.DEVNULL).strip()
            git("init", "-q")
            git("config", "user.name", "Fixture")
            git("config", "user.email", "fixture@example.invalid")
            migration_dir = repo/"src/main/resources/db/migration"
            migration_dir.mkdir(parents=True)
            (migration_dir/"B8__baseline.sql").write_text("SELECT 8;\n")
            git("add", "."); git("commit", "-qm", "old")
            current = git("rev-parse", "HEAD")
            (migration_dir/"V17__tags.sql").write_text("SELECT 17;\n")
            git("add", "."); git("commit", "-qm", "new")
            target = git("rev-parse", "HEAD")
            validator = root/"validator.py"
            validator.write_text("print("+repr("operator-required" if scenario=="unknown-plan" else
                                              f"migration-automatic {from_version} {to_version}")+")\n")
            # Redirect only the root-installed file and owner check in this disposable copy.
            source = SCRIPT.read_text().replace("/usr/local/libexec/tring-validate-compatible-migrations", str(validator))
            source = source.replace(' "$(stat -c %u "$validator")" == 0 ', f' "$(stat -c %u "$validator")" == {os.getuid()} ')
            helper = root/"helper.sh"; helper.write_text(source)
            backup = root/"backup"; backup.mkdir(mode=0o700)
            keys = root/"keys"; keys.mkdir(mode=0o700)
            (root/"ACTIVE_RELEASE").write_text("blue "+current+"\n")
            (root/"DEPLOYED_SHA").write_text(current+"\n")
            for name in ("compose.yaml","pg-admin.env"):
                (root/name).touch(mode=0o600)
            app = {"JWT_SECRET":JWT, "TRING_DDAY_KEYRING":AES,
                   "TRING_TAG_NAME_INDEX_KEY":HMAC_KEY}
            if scenario=="missing-key":app.pop("TRING_TAG_NAME_INDEX_KEY")
            if scenario=="bad-key":app["TRING_TAG_NAME_INDEX_KEY"]="not-hex-key"
            if scenario=="same-key":app["TRING_TAG_NAME_INDEX_KEY"]="a"*64
            if scenario=="bad-jwt":app["JWT_SECRET"]="short-secret"
            (root/"app.env").write_text("".join(f"{k}={v}\n" for k,v in app.items()))
            (root/"app.env").chmod(0o600)
            migration_env = root/"migration.env"
            migration_env.write_text(f"TRING_DB_URL={URL}\nTRING_MIGRATION_DB_PASSWORD={PASSWORD}\n")
            if scenario=="unexpected-migration-env":
                migration_env.write_text(migration_env.read_text()+f"JWT_SECRET={JWT}\n")
            migration_env.chmod(0o600)
            state = {"from":from_version, "to":to_version, "version":from_version,
                     "migration_calls":0, "target":target, "candidate":CANDIDATE,
                     "migrator":MIGRATOR, "tooling":TOOLING}
            (root/"state.json").write_text(json.dumps(state))
            env = dict(os.environ, PATH=str(bin_dir)+os.pathsep+os.environ["PATH"],
                       FIXTURE_ROOT=temp, FIXTURE_SCENARIO=scenario,
                       TRING_DEPLOY_MIGRATION_ENV=str(migration_env), TRING_DEPLOY_BACKUP_DIR=str(backup),
                       TRING_DEPLOY_BACKUP_KEY_DIR=str(keys), TRING_DEPLOY_SQL_MIGRATOR_IMAGE=MIGRATOR,
                       TRING_DEPLOY_SQL_MIGRATOR_REVISION=TOOLING)
            cmd = ["bash",str(helper),"blue",current,target,DB,CANDIDATE,str(repo),str(from_version),str(to_version)]
            if lock:
                cmd = ["bash","-c",'exec 9>.app-deploy.lock; flock -n 9; exec "$@"',"fixture"]+cmd
            result = subprocess.run(cmd,cwd=root,env=env,capture_output=True,text=True,timeout=30)
            for secret in (JWT, AES, HMAC_KEY, PASSWORD, RUNTIME_PASSWORD):
                self.assertNotIn(secret,result.stdout+result.stderr)
            return (result, json.loads((root/"state.json").read_text()),
                    (root/".app-deploy-pending").exists(), len(list(backup.iterdir())),
                    len(list(backup.glob("*/INCOMPLETE"))))

    def test_success_backup_before_migration_pinned_and_pending(self):
        for scenario in ("ok","java-heap"):
            with self.subTest(scenario=scenario):
                result,state,pending,backups,incomplete=self.run_case(scenario)
                self.assertEqual(result.returncode,0,result.stderr)
                self.assertEqual((state["migration_calls"], state["version"],pending,backups,incomplete),(1,17,True,1,0))

    def test_preflight_failures_never_backup_or_migrate(self):
        scenarios=("missing-key","bad-key","same-key","bad-jwt","unexpected-migration-env",
                   "compose-override","java-override","java-property","java-agent","java-injection","java-mismatch","active-key-mismatch","bad-pin","unknown-plan","failed-history")
        for scenario in scenarios:
            with self.subTest(scenario=scenario):
                result,state,pending,backups,_=self.run_case(scenario)
                self.assertNotEqual(result.returncode,0)
                self.assertEqual((state["migration_calls"],pending,backups),(0,False,0))

    def test_wrong_persisted_marker_denies_before_backup(self):
        result,state,pending,backups,_=self.run_case("wrong-marker",from_version=17,to_version=18)
        self.assertNotEqual(result.returncode,0)
        self.assertEqual((state["migration_calls"],pending,backups),(0,False,0))

    def test_missing_lock_denies_before_backup(self):
        result,state,pending,backups,_=self.run_case("ok",lock=False)
        self.assertNotEqual(result.returncode,0)
        self.assertEqual((state["migration_calls"],pending,backups),(0,False,0))

    def test_backup_failure_is_before_pending(self):
        result,state,pending,backups,incomplete=self.run_case("backup-fail")
        self.assertNotEqual(result.returncode,0)
        self.assertEqual((state["migration_calls"],pending,backups,incomplete),(0,False,1,1))

    def test_migration_failure_and_existing_metadata_change_retain_pending(self):
        for scenario in ("migration-fail","metadata-change"):
            with self.subTest(scenario=scenario):
                result,state,pending,backups,incomplete=self.run_case(scenario)
                self.assertNotEqual(result.returncode,0)
                self.assertEqual((state["migration_calls"],pending,backups,incomplete),(1,True,1,0))


if __name__ == "__main__":
    unittest.main()