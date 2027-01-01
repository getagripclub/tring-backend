"""Read-only deployment classification over disposable Git histories."""
import os
import shutil
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT=Path(__file__).with_name("classify-production-deploy.sh").resolve()


@unittest.skipUnless(os.name == "posix", "production workflow runs on Linux")
class ClassifyTest(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.repo=Path(temp.name)
        self.git("init","-q","-b","main")
        self.base=self.commit({"README.md":"initial"})

    def git(self,*args):
        return subprocess.check_output(["git","-C",str(self.repo),*args],text=True).strip()

    def commit(self,files):
        for name,value in files.items():
            path=self.repo/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_text(value)
        self.git("add",".")
        self.git("-c","user.name=Fixture","-c","user.email=fixture@example.invalid","commit","--no-gpg-sign","-qm","fixture change")
        return self.git("rev-parse","HEAD")

    def run_classifier(self,before,target,ref="refs/heads/main",env=None):
        return subprocess.run(["bash",str(SCRIPT),ref,before,target],cwd=self.repo,capture_output=True,text=True,env=env)

    def test_ordinary_code(self):
        target=self.commit({"src/main/kotlin/Foo.kt":"ordinary"})
        result=self.run_classifier(self.base,target)
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertEqual(result.stdout.strip(),"automatic")

    def test_verification_only_exact_allowlist(self):
        target=self.commit({
            ".github/pull_request_template.md":"policy",
            ".github/workflows/pr-policy.yml":"policy workflow",
            "docs/contributing.md":"docs",
            "scripts/github-workflow.mjs":"policy",
            "scripts/github-workflow.test.mjs":"policy test",
        })
        result=self.run_classifier(self.base,target)
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertEqual(result.stdout.strip(),"verification-only")
        self.git("-c","user.name=Fixture","-c","user.email=fixture@example.invalid","commit","--allow-empty","--no-gpg-sign","-qm","empty")
        empty=self.git("rev-parse","HEAD")
        self.assertEqual(self.run_classifier(target,empty).stdout.strip(),"verification-only")

    def test_policy_and_unknown_or_application_changes_remain_automatic(self):
        for path in ("src/main/kotlin/Foo.kt","docs/contributing.md.extra","scripts/new-script.sh","README.md"):
            before=self.git("rev-parse","HEAD")
            target=self.commit({"scripts/github-workflow.mjs":path,path:"changed"})
            result=self.run_classifier(before,target)
            self.assertEqual(result.returncode,0,result.stderr)
            self.assertEqual(result.stdout.strip(),"automatic")

    def test_policy_deletion_and_rename_outside_allowlist(self):
        before=self.commit({"scripts/github-workflow.mjs":"policy"})
        path=self.repo/"scripts/github-workflow.mjs"
        path.unlink()
        target=self.commit({"docs/contributing.md":"docs"})
        self.assertEqual(self.run_classifier(before,target).stdout.strip(),"verification-only")
        before=self.commit({"scripts/github-workflow.mjs":"restored"})
        path.rename(self.repo/"scripts/not-allowlisted.mjs")
        target=self.commit({"docs/contributing.md":"rename"})
        self.assertEqual(self.run_classifier(before,target).stdout.strip(),"automatic")
        before=self.commit({"scripts/runtime.sh":"runtime"})
        (self.repo/"scripts/runtime.sh").unlink()
        target=self.commit({"docs/contributing.md":"delete"})
        self.assertEqual(self.run_classifier(before,target).stdout.strip(),"automatic")

    def test_git_diff_error_is_never_automatic_or_verification_only(self):
        target=self.commit({"docs/contributing.md":"docs"})
        with tempfile.TemporaryDirectory() as directory:
            git=Path(directory)/"git"
            git.write_text("""#!/bin/sh
if [ "$1" = ls-tree ] && [ "$FAIL_DIFF" = protected ]; then exit 2; fi
if [ "$1" = diff ]; then
    case "$*" in
        *'(top,exclude,literal)'*) exit 2 ;;
    esac
fi
exec "$REAL_GIT" "$@"
""")
            git.chmod(0o755)
            for stage in ("protected","remaining"):
                env={**os.environ,"REAL_GIT":shutil.which("git"),"FAIL_DIFF":stage,
                     "PATH":directory+os.pathsep+os.environ["PATH"]}
                result=self.run_classifier(self.base,target,env=env)
                self.assertNotEqual(result.returncode,0)
                self.assertEqual(result.stdout,"")
                self.assertIn("classification",result.stderr)

    def test_tooling_changes_need_operator_installation(self):
        target=self.commit({"scripts/classify-production-deploy.sh":"new classifier"})
        result=self.run_classifier(self.base,target)
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertEqual(result.stdout.strip(),"operator-required")

    def test_exact_reviewed_migration_with_manifest(self):
        import hashlib,json
        old=self.commit({"src/main/resources/db/migration/V14__fixture.sql":"SELECT 14;"})
        migration="src/main/resources/db/migration/V15__fixture.sql"
        sql="SELECT 15;"
        manifest={"format":1,"migrations":[{
            "version":15,"sql":{"path":migration,"sha256":hashlib.sha256(sql.encode()).hexdigest()},
            "minimum_compatible":{"revision":old,"schema_version":14},"companions":[],
            "required_env":[],"reason":"Fixture","compatibility_evidence":"Fixture"
        }]}
        target=self.commit({migration:sql,"deployment/reviewed-migrations.json":json.dumps(manifest)})
        result=self.run_classifier(old,target)
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertEqual(result.stdout.strip(),"migration-automatic")

    def test_safe_runtime_only_is_automatic_without_sql(self):
        path = "src/main/resources/application.properties"
        before = self.commit({path: "spring.datasource.url=jdbc:postgresql://localhost/fixture\n"})
        target = self.commit({path: "spring.datasource.url=jdbc:postgresql://localhost/fixture\n"
                                    "management.endpoint.health.show-details=never\n"})
        self.assertEqual(self.run_classifier(before,target).stdout.strip(),"automatic")
        unsafe = self.commit({path: "spring.datasource.url=jdbc:postgresql://other/fixture\n"
                                    "management.endpoint.health.show-details=never\n"})
        self.assertEqual(self.run_classifier(target,unsafe).stdout.strip(),"operator-required")

    def test_protected_only_and_mixed(self):
        for files in ({"src/main/resources/db/migration/V13__fixture.sql":"SELECT 1"},
                      {"compose.yml":"changed","src/main/kotlin/Foo.kt":"ordinary"},
                      {"src/main/resources/protected.txt":"changed","docs/contributing.md":"policy"}):
            before=self.git("rev-parse","HEAD")
            target=self.commit(files)
            result=self.run_classifier(before,target)
            self.assertEqual(result.returncode,0,result.stderr)
            self.assertEqual(result.stdout.strip(),"operator-required")

    def test_protected_deletion_or_rename(self):
        before=self.commit({"src/main/resources/fixture.txt":"protected"})
        path=self.repo/"src/main/resources/fixture.txt"
        path.rename(self.repo/"fixture.txt")
        target=self.commit({"README.md":"rename"})
        self.assertEqual(self.run_classifier(before,target).stdout.strip(),"operator-required")

    def test_missing_zero_unknown_same_or_wrong_target(self):
        target=self.commit({"README.md":"next"})
        for before,after in (("",target),("0"*40,target),("f"*40,target),(target,target),(self.base,self.base)):
            with self.subTest(before=before,after=after):
                result=self.run_classifier(before,after)
                self.assertNotEqual(result.returncode,0)
                self.assertEqual(result.stdout,"")

    def test_workflow_classification_is_read_only_and_gates_ssh_job(self):
        workflow=SCRIPT.parent.parent/".github/workflows/deploy.yml"
        content=workflow.read_text()
        classifier, deploy=content.split("\n  classify:",1)[1].split("\n  deploy:",1)
        self.assertNotIn("secrets.",classifier)
        self.assertNotIn("environment:",classifier)
        self.assertIn("persist-credentials: false",classifier)
        self.assertIn("fetch-depth: 0",classifier)
        self.assertIn("operator-required",classifier)
        self.assertIn("verification-only",classifier)
        self.assertIn("needs: verify",classifier)
        self.assertIn("not deployed",classifier)
        self.assertIn("needs.classify.outputs.mode == 'automatic'",deploy)
        self.assertIn("needs.classify.outputs.mode == 'migration-automatic'",deploy)
        self.assertIn("needs: [verify, classify]",deploy)

    def test_wrong_branch_or_divergent_history(self):
        target=self.commit({"README.md":"new"})
        self.assertNotEqual(self.run_classifier(self.base,target,"refs/heads/feature").returncode,0)
        self.git("checkout","-qb","other",self.base)
        diverged=self.commit({"other.txt":"diverged"})
        self.git("checkout","-q","main")
        result=self.run_classifier(diverged,target)
        self.assertNotEqual(result.returncode,0)
        self.assertEqual(result.stdout,"")


if __name__=="__main__":unittest.main()
