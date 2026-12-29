import hashlib
from datetime import datetime, timezone
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("approval", Path(__file__).with_name("validate-reviewed-rls-plan.py"))
approval = importlib.util.module_from_spec(spec)
spec.loader.exec_module(approval)


class ReviewedPlanTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.current, self.target, self.standby = "1" * 40, "2" * 40, "3" * 40
        self.path = self.root / (self.target + ".json")
        self.files = sorted(approval.ALLOWED_GUARDED | {"src/main/kotlin/club/getagrip/tring/auth/AuthService.kt"})
        self.plan = dict(current=self.current, target=self.target, standby=self.standby, ci_run="123",
                         restore_evidence={
                             "backup_id":"rls-preflight-20261229T070000Z-abcdef123456",
                             "archive_sha256":"a"*64, "aggregate_sha256":"b"*64,
                             "restored_at_utc":datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                             "keyring_present":True,"offsite_status":"verified"},
                         changed_paths=self.files,
                         sql_sha256={p: hashlib.sha256(p.encode()).hexdigest() for p in approval.MIGRATIONS})

    def fake_git(self, repo, mode, *args):
        if mode == "merge-base":
            if self.plan.get("standby") == "4" * 40:
                raise ValueError("not compatible")
            return b""
        if mode == "diff":
            return "\n".join(self.files).encode()
        return args[-1].split(":", 1)[1].encode()

    def run_plan(self):
        self.path.write_text(json.dumps(self.plan), encoding="utf-8")
        with patch.object(approval, "secure_path"), patch.object(approval, "git_bytes", self.fake_git):
            approval.validate(self.root, self.current, self.target, self.standby, self.root)

    def test_exact_approval(self):
        self.run_plan()

    def test_revision_mismatch(self):
        self.plan["current"] = "3" * 40
        with self.assertRaises(ValueError):
            self.run_plan()

    def test_wrong_standby_revision(self):
        self.plan["standby"] = "4" * 40
        with self.assertRaises(ValueError):
            self.run_plan()

    def test_hash_mismatch(self):
        self.plan["sql_sha256"][approval.MIGRATIONS[0]] = "0" * 64
        with self.assertRaises(ValueError):
            self.run_plan()

    def test_expired_restore_or_unapproved_offsite_risk(self):
        self.plan["restore_evidence"]["restored_at_utc"] = "2000-01-01T00:00:00Z"
        with self.assertRaises(ValueError):
            self.run_plan()
        self.plan["restore_evidence"]["restored_at_utc"] = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        self.plan["restore_evidence"]["offsite_status"] = "unverified"
        with self.assertRaises(ValueError):
            self.run_plan()

    def test_missing_restore_evidence(self):
        self.plan["restore_evidence"] = ""
        with self.assertRaises(ValueError):
            self.run_plan()

    def test_unlisted_diff(self):
        self.files.append("docs/unreviewed.md")
        self.plan["changed_paths"] = self.plan["changed_paths"][:-1]
        with self.assertRaises(ValueError):
            self.run_plan()

    def test_extra_guarded_path_even_when_declared(self):
        self.files.append("compose.yml")
        with self.assertRaises(ValueError):
            self.run_plan()

    def test_permission_rejects_symlink_or_other_owner(self):
        with patch.object(Path, "lstat") as lstat:
            lstat.return_value.st_mode = 0o100600
            lstat.return_value.st_uid = 1000
            with self.assertRaises(ValueError):
                approval.secure_path(self.path)
            lstat.return_value.st_uid = 0
            lstat.return_value.st_mode = 0o120777
            with self.assertRaises(ValueError):
                approval.secure_path(self.path)
            lstat.return_value.st_mode = 0o100666
            with self.assertRaises(ValueError):
                approval.secure_path(self.path)


if __name__ == "__main__":
    unittest.main()
