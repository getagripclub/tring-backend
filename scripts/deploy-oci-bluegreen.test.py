"""Blue-green deployment tests with fake Docker/Nginx/HTTP and no network."""
import json
import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT=pathlib.Path(__file__).with_name("deploy-oci-bluegreen.sh").resolve()
OLD,NEW="1"*40,"2"*40
BASE="""name: tring-pg
services:
  db:
    image: postgres:17
  app:
    image: tring-app:old
    ports:
    - 127.0.0.1:18088:8080
  app-green:
    image: tring-app:old
    ports:
    - 127.0.0.1:18091:8080
"""
FAKE=r'''#!/usr/bin/env python3
import json,os,pathlib,re,sys
name=pathlib.Path(sys.argv[0]).name
args=sys.argv[1:]
root=pathlib.Path(os.environ["TEST_ROOT"])
scenario=os.environ["SCENARIO"]
state=root/"state.json"
d=json.loads(state.read_text())
with (root/"calls.log").open("a") as f: f.write(name+" "+" ".join(args)+"\n")
def done(code=0):
    tmp=state.with_name(f"state.{os.getpid()}.tmp")
    tmp.write_text(json.dumps(d)); os.replace(tmp,state); sys.exit(code)
if name in ("sleep","flock","chown"): done()
if name=="id": print(0); done()
if name=="stat": print("0" if "%u" in args else "600"); done()
if name=="date": print("1200" if "+%H%M" in args else "2026"); done()
if name=="curl":
    url=args[-1]
    if scenario in ("post-switch","auto-post-switch") and d["route"]=="green" and not d["blue_running"] and "public" in url: done(22)
    if scenario=="public-switch" and d["route"]=="green" and "public" in url: done(22)
    if "-D" in args: print("HTTP/1.1 200 OK\r\nX-Tring-Slot: "+d["route"]+"\r\n")
    elif "health" in url: print('{"status":"UP"}')
    elif "/ping" in url: print('{"status":"ok"}')
    elif "/holidays" in url: print("[]")
    else: print("401")
    done()
if name=="git":
    if "rev-parse" in args: print("3"*40 if scenario=="superseded" else "2"*40)
    if "diff" in args and scenario=="schema": done(1)
    if "archive" in args: sys.stdout.buffer.write(bytes(10240))
    done()
if name!="docker": done(99)
if args[0]=="compose":
    slot={"app":"blue","app-green":"green"}.get(args[-1])
    if "ps" in args:
        if args[-1]=="db": print("d"*64)
        elif d[slot+"_running"] or "--all" in args: print(("a" if slot=="blue" else "b")*64)
    elif "up" in args:
        slot_service=args[-1]
        config=(root/"compose.yaml").read_text()
        match=re.search(r"(?ms)^  "+re.escape(slot_service)+r":\n.*?^    image: tring-app:([^\n]+)",config)
        d[slot+"_image"]="new" if match.group(1)=="2"*40 else "old"
        d[slot+"_running"]=True
    elif "stop" in args: d[slot+"_running"]=False
    elif "config" not in args: done(91)
    done()
if args[0]=="inspect":
    if args[-1]=="d"*64: print("healthy sha256:db")
    else:
        slot="blue" if args[-1]=="a"*64 else "green"
        unhealthy=scenario in ("candidate-fail","auto-candidate-fail") and d[slot+"_image"]=="new"
        if args[-2]=="{{.Image}}":
            print("sha256:"+("new" if scenario=="standby-not-current" else d[slot+"_image"]))
        else:print(("unhealthy" if unhealthy else "healthy")+" sha256:"+d[slot+"_image"])
    done()
if args[0]=="port": done()
if args[:2]==["image","inspect"]:
    print(("sha256:old" if "1"*40 in args[-1] else "sha256:new") if ".Id" in args[-2] else (("2" if args[-1]=="sha256:new" else "1")*40))
    done()
if args[0]=="build": done()
if args[0]=="top":
    # Real Docker expects a PID column in custom ps output.
    if args[-2:]!=["-eo","pid,args"]: done(1)
    print("nginx: worker process is shutting down" if scenario=="draining" and d["route"]=="green" else "nginx: worker process")
    done()
if args[0]=="exec" and args[1]=="tring-router":
    if "reload" in args:
        config=(root/"router"/"default.conf").read_text()
        slot=re.search("X-Tring-Slot (blue|green)",config).group(1)
        if scenario=="reload-fail" and slot=="green": done(1)
        d["route"]=slot
    done()
done(98)
'''

class BlueGreenTest(unittest.TestCase):
    def run_case(self, scenario, initial="blue", mode="--apply"):
        with tempfile.TemporaryDirectory() as path:
            root=pathlib.Path(path); mocked=root/"bin"; mocked.mkdir()
            for name in ("docker","git","curl","sleep","flock","date","chown","id","stat"):
                f=mocked/name; f.write_text(FAKE); f.chmod(0o755)
            router=root/"router"; router.mkdir()
            template=SCRIPT.with_name("tring-router.conf.template")
            service="app" if initial=="blue" else "app-green"
            (router/"default.conf").write_text(template.read_text().replace("__TRING_SLOT__",initial).replace("__TRING_APP__","tring-pg-"+service+"-1"))
            (root/"DEPLOYED_SHA").write_text(OLD+"\n")
            (root/"ACTIVE_RELEASE").write_text(initial+" "+OLD+"\n")
            (root/"compose.yaml").write_text(BASE); (root/"app.env").touch()
            (root/"state.json").write_text(json.dumps(dict(route=initial,blue_running=initial=="blue",green_running=initial=="green",blue_image="old",green_image="old")))
            env=dict(os.environ,TEST_ROOT=path,SCENARIO=scenario,TRING_DEPLOY_ROUTER_DIR=str(router),TRING_DEPLOY_PUBLIC_BASE="https://public.test/dday",TRING_DEPLOY_ROUTER_TEMPLATE=str(template))
            env["PATH"]=f"{mocked}:{env['PATH']}"
            # Redirect fixed installed paths only in the disposable test copy.
            compatible_validator=root/"compatible.py"
            compatible_validator.write_text(
                "import os\ns=os.environ['SCENARIO']\n"
                "print('operator-required' if s=='schema' else 'migration-automatic 14 17' if s.startswith('auto-') else 'automatic')\n"
            )
            compatible_helper=root/"compatible-helper"
            compatible_helper.write_text(
                '#!/usr/bin/env bash\necho compatible-helper >> calls.log\n'
                '[[ $SCENARIO != auto-preflight-fail ]] || exit 1\n'
                'echo "$1 $2 $3" > .app-deploy-pending\n'
                '[[ $SCENARIO != auto-migration-fail ]]\n'
            )
            compatible_helper.chmod(0o755)
            script=root/"bluegreen.sh"
            script.write_text(SCRIPT.read_text()
                .replace("/usr/local/libexec/tring-validate-compatible-migrations",str(compatible_validator))
                .replace("/usr/local/libexec/tring-compatible-migration",str(compatible_helper)))
            if mode=="--apply-reviewed-rls":
                # Redirect fixed reviewed-installation paths only in a disposable script copy.
                config=root/"host.conf"
                config.write_text(f"TRING_DEPLOY_RELEASE_DIR={root}\nTRING_DEPLOY_MIGRATION_ENV={root}/migration.env\nTRING_DEPLOY_BACKUP_DIR={root}/backup\nTRING_DEPLOY_BACKUP_KEY_DIR={root}/keys\n")
                (root/"pg-admin.env").touch()
                approved=root/"approved";approved.mkdir()
                validator=root/"validator.py"
                validator.write_text("import os,sys; sys.exit(1 if os.environ['SCENARIO'] in ('approval-refused','standby-not-current') else 0)\n")
                helper=root/"helper"
                helper.write_text('#!/usr/bin/env bash\necho "$1 $2 $3" > .app-deploy-pending\necho migration-helper >> calls.log\n[[ $SCENARIO != migration-fail ]]\n')
                helper.chmod(0o755)
                script=root/"reviewed.sh"
                script.write_text(SCRIPT.read_text().replace("/etc/tring-deploy.conf",str(config))
                    .replace("/etc/tring-deploy-approved",str(approved))
                    .replace("/usr/local/libexec/tring-validate-reviewed-rls-plan",str(validator))
                    .replace("/usr/local/libexec/tring-reviewed-rls-migration",str(helper)))
            cmd=["bash",str(script),mode]+([NEW] if mode in ("--apply","--apply-reviewed-rls") else [])
            r=subprocess.run(cmd,cwd=path,env=env,text=True,capture_output=True,timeout=30)
            return r,json.loads((root/"state.json").read_text()),(root/"ACTIVE_RELEASE").read_text().strip(),(root/"calls.log").read_text(),(root/".app-deploy-pending").exists(),(root/"compose.yaml").read_text()

    def test_read_only_status(self):
        r,d,marker,log,pending,config=self.run_case("ok",mode="--check")
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertNotIn("docker build",log)
        self.assertEqual(marker,"blue "+OLD)

    def test_both_slot_directions_start_before_proxy_then_stop(self):
        for old,new,old_service,new_service in [("blue","green","app","app-green"),("green","blue","app-green","app")]:
            with self.subTest(old=old):
                r,d,marker,log,pending,config=self.run_case("ok",initial=old)
                self.assertEqual(r.returncode,0,r.stderr)
                self.assertEqual(d["route"],new)
                self.assertTrue(d[new+"_running"]); self.assertFalse(d[old+"_running"])
                self.assertEqual(marker,new+" "+NEW)
                self.assertLess(log.index("up -d --no-deps --no-build "+new_service),log.index("nginx -s reload"))
                self.assertLess(log.index("nginx -s reload"),log.index("stop -t 30 "+old_service))
                self.assertFalse(pending)

    def test_operator_same_image_rehearsal_switches_without_build(self):
        r,d,marker,log,pending,config=self.run_case("ok",mode="--rehearse")
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertEqual(d["route"],"green")
        self.assertEqual(marker,"green "+OLD)
        self.assertNotIn("docker build",log)
        self.assertFalse(pending)

    def test_candidate_failed_keeps_blue_route(self):
        r,d,marker,log,pending,config=self.run_case("candidate-fail")
        self.assertNotEqual(r.returncode,0,r.stderr)
        self.assertNotIn("nginx -s reload",log)
        self.assertEqual(d["route"],"blue")
        self.assertTrue(d["blue_running"]); self.assertFalse(d["green_running"])
        self.assertEqual(config,BASE); self.assertFalse(pending)

    def test_failed_reload_or_public_check_restores_blue(self):
        for scenario in ("reload-fail","public-switch","post-switch"):
            with self.subTest(scenario=scenario):
                r,d,marker,log,pending,config=self.run_case(scenario)
                self.assertNotEqual(r.returncode,0,r.stderr)
                self.assertEqual(d["route"],"blue")
                self.assertTrue(d["blue_running"]); self.assertFalse(d["green_running"])
                self.assertEqual(marker,"blue "+OLD); self.assertFalse(pending)

    def test_long_drain_leaves_old_app_running(self):
        r,d,marker,log,pending,config=self.run_case("draining")
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertTrue(d["blue_running"]); self.assertTrue(d["green_running"])
        self.assertEqual(d["route"],"green"); self.assertNotIn("stop -t 30 app\n",log)
        self.assertFalse(pending)

    def test_compatible_migration_runs_before_candidate_and_switch(self):
        r,d,marker,log,pending,config=self.run_case("auto-success")
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertEqual(marker,"green "+NEW)
        self.assertLess(log.index("docker build"),log.index("\ncompatible-helper\n"))
        self.assertLess(log.index("\ncompatible-helper\n"),log.index("up -d --no-deps --no-build app-green"))
        self.assertLess(log.index("up -d --no-deps --no-build app-green"),log.index("nginx -s reload"))
        self.assertFalse(pending)

    def test_compatible_preflight_failure_has_no_pending_or_candidate(self):
        r,d,marker,log,pending,config=self.run_case("auto-preflight-fail")
        self.assertNotEqual(r.returncode,0,r.stderr)
        self.assertIn("\ncompatible-helper\n",log)
        self.assertNotIn("up -d --no-deps --no-build app-green",log)
        self.assertNotIn("nginx -s reload",log)
        self.assertFalse(pending);self.assertEqual(marker,"blue "+OLD)

    def test_compatible_failure_retains_pending_after_migration(self):
        for scenario in ("auto-migration-fail","auto-candidate-fail","auto-post-switch"):
            with self.subTest(scenario=scenario):
                r,d,marker,log,pending,config=self.run_case(scenario)
                self.assertNotEqual(r.returncode,0,r.stderr)
                self.assertIn("\ncompatible-helper\n",log)
                self.assertTrue(pending)
                self.assertEqual(d["route"],"blue")
                self.assertTrue(d["blue_running"])
                self.assertEqual(marker,"blue "+OLD)

    def test_reviewed_refuses_invalid_approval_or_old_standby_before_build(self):
        for scenario in ("approval-refused","standby-not-current"):
            r,d,marker,log,pending,config=self.run_case(scenario,mode="--apply-reviewed-rls")
            self.assertNotEqual(r.returncode,0,r.stderr)
            self.assertNotIn("docker build",log);self.assertNotIn("migration-helper",log)
            self.assertEqual(d["route"],"blue");self.assertFalse(pending)

    def test_reviewed_success_routes_after_migration(self):
        r,d,marker,log,pending,config=self.run_case("ok",mode="--apply-reviewed-rls")
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertEqual(d["route"],"green");self.assertEqual(marker,"green "+NEW)
        self.assertLess(log.index("migration-helper"),log.index("up -d --no-deps --no-build app-green"))
        self.assertFalse(pending)

    def test_reviewed_failure_preserves_pending_and_old_route(self):
        for scenario in ("migration-fail","candidate-fail","post-switch"):
            r,d,marker,log,pending,config=self.run_case(scenario,mode="--apply-reviewed-rls")
            self.assertNotEqual(r.returncode,0,r.stderr)
            self.assertIn("migration-helper",log);self.assertTrue(pending)
            self.assertEqual(d["route"],"blue");self.assertTrue(d["blue_running"])

    def test_schema_or_superseded_never_builds_or_switches(self):
        for scenario in ("schema","superseded"):
            r,d,marker,log,pending,config=self.run_case(scenario)
            self.assertNotIn("docker build",log)
            self.assertEqual(d["route"],"blue")
            self.assertEqual(marker,"blue "+OLD)

if __name__ == "__main__": unittest.main()
