"""Read-only deployment classification over disposable Git histories."""
import os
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

    def run_classifier(self,before,target,ref="refs/heads/main"):
        return subprocess.run(["bash",str(SCRIPT),ref,before,target],cwd=self.repo,capture_output=True,text=True)

    def test_ordinary_code(self):
        target=self.commit({"src/main/kotlin/Foo.kt":"ordinary"})
        result=self.run_classifier(self.base,target)
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertEqual(result.stdout.strip(),"automatic")

    def test_protected_only_and_mixed(self):
        for files in ({"src/main/resources/db/migration/V13__fixture.sql":"SELECT 1"},
                      {"compose.yml":"changed","src/main/kotlin/Foo.kt":"ordinary"}):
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
        self.assertIn("not deployed",classifier)
        self.assertIn("needs.classify.outputs.mode == 'automatic'",deploy)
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
