"""Synthetic Git-history tests for the host-installed data-only review validator."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("validate-compatible-migrations.py").resolve()
ROOT = "src/main/resources/db/migration"
MANIFEST = "deployment/reviewed-migrations.json"
COMPANION = "src/main/resources/application.properties"
TOOL = "scripts/tring-compatible-migration.sh"


def sha(text):
    return hashlib.sha256(text.encode()).hexdigest()


def fp(text):
    return {"sha256": sha(text), "mode": "100644"}


class CompatibleMigrationTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.repo = Path(directory.name)
        self.git("init", "-q", "-b", "main")
        self.git("config", "core.autocrlf", "false")
        self.base = self.commit({f"{ROOT}/V14__old.sql": "SELECT 14;\n", COMPANION: "old\n"})

    def git(self, *args):
        return subprocess.check_output(["git", "-C", str(self.repo), *args], stderr=subprocess.PIPE, text=True).strip()

    def commit(self, files):
        for name, content in files.items():
            path = self.repo / name
            if content is None:
                path.unlink()
            else:
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content, encoding="utf-8", newline="\n")
        self.git("add", "-A")
        self.git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                 "commit", "--no-gpg-sign", "-qm", "fixture")
        return self.git("rev-parse", "HEAD")

    def record(self, version, *, minimum=None, schema=14, companions=None, required=None):
        path = f"{ROOT}/V{version}__new.sql"
        sql = f"SELECT {version};\n"
        return {
            "version": version,
            "sql": {"path": path, "sha256": sha(sql)},
            "minimum_compatible": {"revision": minimum or self.base, "schema_version": schema},
            "companions": companions or [],
            "required_env": required or [],
            "reason": "Fixture only; additive review.",
            "compatibility_evidence": "Fixture only; compatibility evidence.",
        }, (path, sql)

    def manifest(self, *reviews):
        return json.dumps({"format": 1, "migrations": reviews})

    def reviewed(self, first=15, last=15, companions=None, **extra_files):
        entries, files = [], dict(extra_files)
        for version in range(first, last + 1):
            record, (path, sql) = self.record(version, companions=companions if version == last else None)
            entries.append(record)
            files[path] = sql
        files[MANIFEST] = self.manifest(*entries)
        return self.commit(files), entries

    def run_validator(self, current, target, tooling=None):
        args = [sys.executable, str(SCRIPT), str(self.repo), current, target]
        if tooling:
            args.extend(["--tooling-revision", tooling])
        return subprocess.run(args, capture_output=True, text=True, timeout=20)

    def expect(self, expected, current, target, tooling=None):
        result = self.run_validator(current, target, tooling)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), expected)
        self.assertEqual(result.stderr, "")

    def refuse(self, current, target, tooling=None):
        result = self.run_validator(current, target, tooling)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, "")

    def test_no_protected_changes(self):
        target = self.commit({"src/main/kotlin/Fixture.kt": "normal"})
        self.expect("automatic", self.base, target)

    def test_safe_health_config_only(self):
        base = self.commit({COMPANION: "spring.datasource.url=jdbc:postgresql://localhost/fixture\n"})
        health = ("management.endpoint.health.show-details=never\n"
                  "management.endpoint.health.show-components=never\n"
                  "management.endpoint.health.group.readiness.include=readinessState,db\n")
        target = self.commit({COMPANION: "spring.datasource.url=jdbc:postgresql://localhost/fixture\n"
                              "# Health checks\n" + health})
        self.expect("automatic", base, target)
        self.expect("operator-required", self.base, target)

    def test_unsafe_config_still_requires_review(self):
        base_text = ("spring.datasource.url=jdbc:postgresql://localhost/fixture\n"
                     "tring.auth.jwt-secret=fixture\n")
        base = self.commit({COMPANION: base_text})
        health = "management.endpoint.health.show-details=never\n"
        for config in (
            base_text.replace("localhost", "other") + health,
            base_text.replace("jwt-secret=fixture", "jwt-secret=changed") + health,
            base_text + "spring.flyway.enabled=false\n" + health,
            base_text + "management.endpoint.health.show-details=always\n",
            base_text + "management.endpoint.health.group.readiness.include=readinessState\n",
            base_text + health + "management.endpoint.health.show-details=always\n",
            base_text + health + "management.endpoint.health.showDetails=always\n",
            base_text + "#---\n" + health,
            base_text + "spring.config.import=optional:file:/fixture\n" + health,
            base_text + "management.endpoint.health.show-details\\=never\n",
            base_text + "management.endpoint.health.show-details:never\n",
        ):
            self.git("checkout", "-q", "--detach", base)
            target = self.commit({COMPANION: config})
            self.expect("operator-required", base, target)
        self.git("checkout", "-q", "--detach", base)
        target = self.commit({COMPANION: base_text + health, f"{ROOT}/V15__unknown.sql": "SELECT 15;"})
        self.expect("operator-required", base, target)
        self.git("checkout", "-q", "--detach", base)
        target = self.commit({COMPANION: base_text + health, "compose.yml": "changed"})
        self.expect("operator-required", base, target)
        self.git("checkout", "-q", "--detach", base)
        safe = self.commit({COMPANION: base_text + health})
        removed = self.commit({COMPANION: base_text})
        self.expect("operator-required", safe, removed)

    def test_exact_contiguous_review_with_companion(self):
        companion = {"path": COMPANION, "before": fp("old\n"), "after": fp("new\n")}
        target, _ = self.reviewed(last=17, companions=[companion], **{COMPANION: "new\n"})
        self.expect("migration-automatic 14 17", self.base, target)

    def test_next_review_and_history_immutability(self):
        first, records = self.reviewed()
        second, (path, sql) = self.record(16)
        target = self.commit({path: sql, MANIFEST: self.manifest(*records, second)})
        self.expect("migration-automatic 15 16", first, target)
        self.expect("migration-automatic 14 16", self.base, target)
        records[0]["reason"] = "Retrospectively changed review."
        changed = self.commit({MANIFEST: self.manifest(*records, second)})
        self.expect("operator-required", target, changed)
        self.expect("operator-required", first, changed)

    def test_unknown_modified_deleted_or_noncontiguous_sql(self):
        for files in (
            {f"{ROOT}/V15__unknown.sql": "SELECT 15;"},
            {f"{ROOT}/V14__old.sql": "changed"},
            {f"{ROOT}/V14__old.sql": None},
            {f"{ROOT}/B15__baseline.sql": "SELECT 15;"},
        ):
            self.git("checkout", "-q", "--detach", self.base)
            target = self.commit(files)
            self.expect("operator-required", self.base, target)
        self.git("checkout", "-q", "--detach", self.base)
        target, _ = self.reviewed(first=16, last=16)
        self.expect("operator-required", self.base, target)

    def test_sql_checksum_and_unlisted_protected_changes(self):
        target, _ = self.reviewed()
        modified = self.commit({f"{ROOT}/V15__new.sql": "SELECT 99;\n"})
        self.expect("operator-required", self.base, modified)
        self.git("checkout", "-q", "--detach", target)
        unexpected = self.commit({COMPANION: "unreviewed"})
        self.expect("operator-required", self.base, unexpected)
        self.expect("operator-required", target, unexpected)

    def test_companion_pre_and_post_fingerprints_mandatory(self):
        for before, after in ((fp("wrong"), fp("new")), (fp("old\n"), fp("wrong"))):
            self.git("checkout", "-q", "--detach", self.base)
            companion = {"path": COMPANION, "before": before, "after": after}
            target, _ = self.reviewed(companions=[companion], **{COMPANION: "new"})
            self.expect("operator-required", self.base, target)

    def test_companion_sequence_is_chained(self):
        one, (one_path, one_sql) = self.record(15, companions=[
            {"path": COMPANION, "before": fp("old\n"), "after": fp("middle\n")}])
        first = self.commit({one_path: one_sql, COMPANION: "middle\n", MANIFEST: self.manifest(one)})
        two, (two_path, two_sql) = self.record(16, companions=[
            {"path": COMPANION, "before": fp("middle\n"), "after": fp("final\n")}])
        target = self.commit({two_path: two_sql, COMPANION: "final\n", MANIFEST: self.manifest(one, two)})
        self.expect("migration-automatic 14 16", self.base, target)
        self.expect("migration-automatic 15 16", first, target)

    def test_minimum_compatible_revision_and_schema(self):
        one, (one_path, one_sql) = self.record(15)
        first = self.commit({one_path: one_sql, MANIFEST: self.manifest(one)})
        two, (two_path, two_sql) = self.record(16, minimum=first, schema=15)
        target = self.commit({two_path: two_sql, MANIFEST: self.manifest(one, two)})
        self.expect("migration-automatic 15 16", first, target)
        self.expect("operator-required", self.base, target)

    def test_tooling_bootstrap_anchor_is_pinned_and_ci_never_auto_approves(self):
        target, _ = self.reviewed(**{TOOL: "installed engine\n"})
        self.expect("operator-required", self.base, target)
        self.expect("migration-automatic 14 15", self.base, target, target)
        later = self.commit({"src/main/kotlin/Fixture.kt": "ordinary"})
        self.expect("migration-automatic 14 15", self.base, later, target)
        self.expect("automatic", target, later, target)
        changed = self.commit({TOOL: "different engine\n"})
        self.expect("operator-required", self.base, changed, target)
        self.expect("operator-required", target, changed, target)

    def test_manifest_requires_data_only_known_fields_and_environment(self):
        for modification in (
            {"required_env": ["UNREVIEWED_SECRET"]},
            {"required_env": ["TRING_TAG_NAME_INDEX_KEY", "TRING_TAG_NAME_INDEX_KEY"]},
            {"reason": ""},
            {"compatibility_evidence": " "},
            {"companions": [{"path": TOOL, "before": None, "after": fp("installed")}]},
            {"unrecognized": True},
        ):
            self.git("checkout", "-q", "--detach", self.base)
            record, (path, sql) = self.record(15)
            record.update(modification)
            target = self.commit({path: sql, MANIFEST: self.manifest(record)})
            self.refuse(self.base, target)
        self.git("checkout", "-q", "--detach", self.base)
        record, (path, sql) = self.record(15, required=["TRING_TAG_NAME_INDEX_KEY"])
        target = self.commit({path: sql, MANIFEST: self.manifest(record)})
        self.expect("migration-automatic 14 15", self.base, target)

    def test_missing_divergent_and_duplicate_manifest_metadata(self):
        target = self.commit({MANIFEST: '{"format":1,"format":1,"migrations":[]}'})
        self.refuse(self.base, target)
        self.refuse("0" * 40, target)
        self.refuse(target, self.base)
        self.refuse(self.base, self.base)
        self.git("checkout", "-q", "--detach", self.base)
        diverged = self.commit({"README.md": "side"})
        self.refuse(diverged, target)
        self.refuse(self.base, target, diverged)


if __name__ == "__main__":
    unittest.main()
