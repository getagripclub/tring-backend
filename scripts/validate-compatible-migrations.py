#!/usr/bin/env python3
"""Classify a verified main revision; execution/DB/credentials remain host-only."""
import argparse
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

MANIFEST = "deployment/reviewed-migrations.json"
APPLICATION_PROPERTIES = "src/main/resources/application.properties"
# Only explicitly reviewed, non-schema health configuration can change without
# an operator. These values preserve public redaction and DB readiness checks.
SAFE_HEALTH_PROPERTIES = {
    "management.endpoint.health.show-details": "never",
    "management.endpoint.health.show-components": "never",
    "management.endpoint.health.probes.enabled": "true",
    "management.endpoint.health.group.liveness.include": "livenessState",
    "management.endpoint.health.group.readiness.include": "readinessState,db",
    "management.endpoint.health.group.optional.include": "optionalModules",
    "management.endpoint.health.group.optional.status.order": "DOWN,OUT_OF_SERVICE,DEGRADED,UNKNOWN,UP",
    "management.endpoint.health.group.optional.status.http-mapping.degraded": "200",
    "management.endpoint.health.group.optional.status.http-mapping.down": "503",
    "management.endpoint.health.group.optional.status.http-mapping.out-of-service": "503",
}
MIGRATION_ROOT = "src/main/resources/db/migration"
MIGRATION_FILE = re.compile(r"src/main/resources/db/migration/V([1-9][0-9]*)__[A-Za-z0-9_]+\.sql")
LEGACY_BASELINE = re.compile(r"src/main/resources/db/migration/B[1-9][0-9]*__[A-Za-z0-9_]+\.sql")
SHA = re.compile(r"[0-9a-f]{40}")
DIGEST = re.compile(r"[0-9a-f]{64}")
PROTECTED = (
    "src/main/resources",
    "src/main/kotlin/club/getagrip/dday/time",
    "src/main/kotlin/club/getagrip/tring/time",
    "src/main/kotlin/club/getagrip/tring/database",
    "compose.yml",
    "compose.pg-cron.yml",
    "Dockerfile.postgres-cron",
    "scripts/provision-db-roles.sql",
    "scripts/provision-db-roles.sh",
    "scripts/provision-refresh-token-cron.sql",
)
TOOLING = frozenset({
    ".github/workflows/ci.yml",
    ".github/workflows/deploy.yml",
    "scripts/bootstrap-oci-bluegreen.sh",
    "scripts/classify-production-deploy.sh",
    "scripts/classify-production-deploy.test.py",
    "scripts/deploy-oci-bluegreen.sh",
    "scripts/deploy-oci-bluegreen.test.py",
    "scripts/deploy-oci-release.sh",
    "scripts/deploy-oci-release.test.py",
    "scripts/deploy-postgres-app.sh",
    "scripts/deploy-postgres-app.test.py",
    "scripts/tring-compatible-migration.sh",
    "scripts/tring-compatible-migration.test.py",
    "scripts/tring-deploy-gate.sh",
    "scripts/tring-deploy-runner.sh",
    "scripts/tring-reviewed-rls-migration.sh",
    "scripts/tring-reviewed-rls-migration.test.py",
    "scripts/tring-router.conf.template",
    "scripts/tring-router-prefix.test.py",
    "scripts/test-reviewed-sql-migration.sh",
    "scripts/validate-compatible-migrations.py",
    "scripts/validate-compatible-migrations.test.py",
    "scripts/validate-reviewed-rls-plan.py",
    "scripts/validate-reviewed-rls-plan.test.py",
    "src/main/kotlin/club/getagrip/tring/TringApplication.kt",
    "src/main/kotlin/club/getagrip/tring/database/ReviewedSqlMigration.kt",
})
# An applied Java migration is immutable, not a reviewable companion.
JAVA_MIGRATION = "src/main/kotlin/club/getagrip/dday/time/UtcTimestampMigration.kt"
REGULAR_MODES = {"100644", "100755"}
KNOWN_REQUIRED_ENV = {"TRING_TAG_NAME_INDEX_KEY"}


class Invalid(ValueError):
    """Malformed metadata, Git history or review input."""


@dataclass(frozen=True)
class Entry:
    mode: str
    kind: str
    oid: str


def git(repo, *args):
    return subprocess.check_output(["git", "-C", str(repo), *args], stderr=subprocess.PIPE)


def commit(repo, revision):
    if not isinstance(revision, str) or not SHA.fullmatch(revision) or revision == "0" * 40:
        raise Invalid("expected non-zero full commit SHA")
    if git(repo, "rev-parse", "--verify", revision + "^{commit}").decode().strip() != revision:
        raise Invalid("expected commit object")


def ancestor(repo, old, new):
    result = subprocess.run(["git", "-C", str(repo), "merge-base", "--is-ancestor", old, new],
                            stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    if result.returncode not in (0, 1):
        raise Invalid("cannot inspect commit ancestry")
    return result.returncode == 0


def tree(repo, revision):
    result = {}
    raw = git(repo, "ls-tree", "-rz", "--full-tree", revision)
    for row in raw.split(b"\0"):
        if not row:
            continue
        header, path = row.split(b"\t", 1)
        mode, kind, oid = header.decode("ascii").split()
        name = path.decode("utf-8")
        if name in result:
            raise Invalid("duplicate tree path")
        result[name] = Entry(mode, kind, oid)
    return result


def blob(repo, entry):
    if entry.kind != "blob" or entry.mode not in REGULAR_MODES:
        raise Invalid("expected regular file")
    return git(repo, "cat-file", "blob", entry.oid)


def fingerprint(repo, entry):
    if entry is None:
        return None
    return {"sha256": hashlib.sha256(blob(repo, entry)).hexdigest(), "mode": entry.mode}


def under(path, root):
    return path == root or path.startswith(root + "/")


def is_tooling(path):
    return any(under(path, name) for name in TOOLING)


def protected(path):
    return any(under(path, name) for name in PROTECTED)


def simple_properties(repo, entry):
    """Recognize only a deliberately small, unambiguous properties syntax.

    Do not approximate Spring's full parser: escapes, continuation, multi-document
    markers, duplicate/relaxed-name aliases and ambiguous syntax fail closed.
    """
    if entry is None or entry.kind != "blob" or entry.mode != "100644":
        return None
    raw = blob(repo, entry)
    if len(raw) > 1024 * 1024 or re.search(rb"[^\x20-\x7e\n]", raw) or b"\\" in raw:
        return None
    values = {}
    names = set()
    for line in raw.decode("ascii").split("\n"):
        if not line or line.startswith("# "):
            continue
        match = re.fullmatch(r"([A-Za-z0-9_.-]+)=(.*)", line)
        if not match:
            return None
        key, value = match.groups()
        normalized = re.sub(r"[^a-z0-9]", "", key.lower())
        if normalized in names:
            return None
        names.add(normalized)
        values[key] = value
    return values


def safe_runtime_config_only(repo, before, after):
    old, new = simple_properties(repo, before), simple_properties(repo, after)
    if old is None or new is None:
        return False
    changed = {key for key in old.keys() | new.keys() if old.get(key) != new.get(key)}
    return all(key in SAFE_HEALTH_PROPERTIES and new.get(key) == SAFE_HEALTH_PROPERTIES[key]
               for key in changed)


def is_companion(path):
    return (isinstance(path, str) and protected(path) and not is_tooling(path)
            and not under(path, MIGRATION_ROOT) and not under(path, JAVA_MIGRATION)
            and all(part not in ("", ".", "..") for part in path.split("/")))


def exact_keys(value, expected):
    return isinstance(value, dict) and set(value) == set(expected)


def integer(value):
    return type(value) is int and value > 0


def digest(value):
    return isinstance(value, str) and DIGEST.fullmatch(value) is not None


def file_fingerprint(value):
    return (exact_keys(value, {"sha256", "mode"}) and digest(value["sha256"])
            and value["mode"] in REGULAR_MODES)


def no_duplicate_keys(pairs):
    value = {}
    for key, item in pairs:
        if key in value:
            raise Invalid("duplicate JSON field")
        value[key] = item
    return value


def parse_manifest(repo, files):
    entry = files.get(MANIFEST)
    if entry is None:
        return []
    if entry.mode != "100644":
        raise Invalid("manifest must be a regular non-executable file")
    raw = blob(repo, entry)
    if len(raw) > 1024 * 1024:
        raise Invalid("manifest too large")
    manifest = json.loads(raw, object_pairs_hook=no_duplicate_keys)
    if not exact_keys(manifest, {"format", "migrations"}) or type(manifest["format"]) is not int or manifest["format"] != 1 \
            or not isinstance(manifest["migrations"], list) or not manifest["migrations"]:
        raise Invalid("invalid migration manifest")
    result = manifest["migrations"]
    previous = None
    for item in result:
        if not exact_keys(item, {"version", "sql", "minimum_compatible", "companions", "required_env", "reason", "compatibility_evidence"}):
            raise Invalid("invalid migration record")
        version, sql, minimum, companions = (item[k] for k in ("version", "sql", "minimum_compatible", "companions"))
        if not integer(version) or (previous is not None and version != previous + 1):
            raise Invalid("review versions must be ordered and contiguous")
        previous = version
        if not exact_keys(sql, {"path", "sha256"}) or not isinstance(sql["path"], str) or not digest(sql["sha256"]):
            raise Invalid("invalid SQL review")
        match = MIGRATION_FILE.fullmatch(sql["path"])
        if not match or int(match.group(1)) != version:
            raise Invalid("SQL path/version mismatch")
        if not exact_keys(minimum, {"revision", "schema_version"}) or not isinstance(minimum["revision"], str) \
                or not SHA.fullmatch(minimum["revision"]) or not integer(minimum["schema_version"]) \
                or minimum["schema_version"] >= version:
            raise Invalid("invalid minimum compatible release")
        required_env = item["required_env"]
        if not isinstance(required_env, list) or any(not isinstance(name, str) or name not in KNOWN_REQUIRED_ENV for name in required_env) \
                or len(set(required_env)) != len(required_env):
            raise Invalid("unknown or duplicate required runtime environment key")
        if any(not isinstance(item[key], str) or not item[key].strip() for key in ("reason", "compatibility_evidence")):
            raise Invalid("review rationale and compatibility evidence required")
        if not isinstance(companions, list):
            raise Invalid("invalid companion list")
        seen = set()
        for companion in companions:
            if not exact_keys(companion, {"path", "before", "after"}) or not is_companion(companion["path"]) \
                    or not file_fingerprint(companion["after"]) \
                    or (companion["before"] is not None and not file_fingerprint(companion["before"])) \
                    or companion["before"] == companion["after"] or companion["path"] in seen:
                raise Invalid("invalid/duplicate companion")
            seen.add(companion["path"])
    return result


def migration_versions(files):
    versions = {}
    for path, entry in files.items():
        if not under(path, MIGRATION_ROOT):
            continue
        m = MIGRATION_FILE.fullmatch(path)
        if not m:
            if LEGACY_BASELINE.fullmatch(path) and entry.kind == "blob" and entry.mode == "100644":
                continue
            return None
        version = int(m.group(1))
        if version in versions or entry.kind != "blob" or entry.mode != "100644":
            return None
        versions[version] = path
    # V6 was implemented as an immutable Java migration.
    if JAVA_MIGRATION in files:
        if 6 in versions:
            return None
        versions[6] = JAVA_MIGRATION
    return versions


def classify(repo, current, target, tooling_revision=None):
    commit(repo, current)
    commit(repo, target)
    if current == target or not ancestor(repo, current, target):
        raise Invalid("target must be a forward descendant")
    old, new = tree(repo, current), tree(repo, target)
    changed = {p for p in old.keys() | new.keys() if old.get(p) != new.get(p)}
    tool_changes = {p for p in changed if is_tooling(p)}
    if tooling_revision is not None:
        commit(repo, tooling_revision)
        if not ancestor(repo, tooling_revision, target):
            raise Invalid("installed tooling anchor must be in target history")
        if tool_changes and current != tooling_revision and ancestor(repo, current, tooling_revision):
            pinned = tree(repo, tooling_revision)
            # A reviewed installation permits only the exact paths/content of that
            # installed engine, never later changes or a file-to-directory expansion.
            tool_changes = {p for p in tool_changes if p not in TOOLING or pinned.get(p) != new.get(p)
                            or old.get(p) == pinned.get(p)}
    if tool_changes:
        return "operator-required"

    current_plan, target_plan = parse_manifest(repo, old), parse_manifest(repo, new)
    if target_plan[:len(current_plan)] != current_plan:
        return "operator-required"
    for item in target_plan:
        entry = new.get(item["sql"]["path"])
        if entry is None or entry.kind != "blob" or entry.mode != "100644" \
                or fingerprint(repo, entry)["sha256"] != item["sql"]["sha256"]:
            return "operator-required"
        minimum = item["minimum_compatible"]["revision"]
        commit(repo, minimum)
        if not ancestor(repo, minimum, target):
            return "operator-required"

    migration_changes = {p for p in changed if under(p, MIGRATION_ROOT) or under(p, JAVA_MIGRATION)}
    if any(p in old for p in migration_changes):
        return "operator-required"  # Never edit, delete, rename, or replace applied SQL/Java/baseline.
    new_sql = {p for p in migration_changes if MIGRATION_FILE.fullmatch(p)}
    if migration_changes != new_sql:
        return "operator-required"
    runtime_changes = {p for p in changed if protected(p) and not is_tooling(p)} - new_sql
    if not new_sql:
        # Schema detection is based on actual migration paths. Independently,
        # permit reviewed safe runtime-only changes; other protected changes
        # still require operator review. A migration continues to require exact
        # companion fingerprints, even for otherwise safe settings.
        if APPLICATION_PROPERTIES in runtime_changes and safe_runtime_config_only(
                repo, old.get(APPLICATION_PROPERTIES), new.get(APPLICATION_PROPERTIES)):
            runtime_changes.remove(APPLICATION_PROPERTIES)
        return "operator-required" if runtime_changes or MANIFEST in changed else "automatic"

    old_versions, new_versions = migration_versions(old), migration_versions(new)
    if not old_versions or not new_versions:
        return "operator-required"
    first, last = max(old_versions), max(new_versions)
    expected = set(range(first + 1, last + 1))
    if not expected or set(new_versions) - set(old_versions) != expected or new_sql != {new_versions[v] for v in expected}:
        return "operator-required"
    if any(new_versions.get(v) != path for v, path in old_versions.items()):
        return "operator-required"
    reviews = {item["version"]: item for item in target_plan}
    if any(v not in reviews for v in expected):
        return "operator-required"
    # Any newly inserted review must describe an actual target SQL version. Do
    # not approve dormant future records or an unreviewed gap.
    if any(item["version"] > last or item["sql"]["path"] != new_versions.get(item["version"]) for item in target_plan):
        return "operator-required"
    # Existing valid review entries may be introduced during the initial bootstrap;
    # later manifest changes can add only the actual new versions, not retroactively
    # declare different reviewed history.
    if MANIFEST in old and {item["version"] for item in target_plan[len(current_plan):]} != expected:
        return "operator-required"

    companion_states = {}
    for version in sorted(expected):
        item = reviews[version]
        minimum = item["minimum_compatible"]
        if first < minimum["schema_version"] or not ancestor(repo, minimum["revision"], current):
            return "operator-required"
        for companion in item["companions"]:
            path = companion["path"]
            before = companion_states[path] if path in companion_states else fingerprint(repo, old.get(path))
            if before != companion["before"]:
                return "operator-required"
            companion_states[path] = companion["after"]
    if runtime_changes != set(companion_states):
        return "operator-required"
    if any(fingerprint(repo, new.get(path)) != after for path, after in companion_states.items()):
        return "operator-required"
    return f"migration-automatic {first} {last}"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("repo", type=Path)
    parser.add_argument("current")
    parser.add_argument("target")
    parser.add_argument("--tooling-revision")
    args = parser.parse_args()
    try:
        print(classify(args.repo, args.current, args.target, args.tooling_revision))
    except (Invalid, OSError, subprocess.CalledProcessError, ValueError, TypeError, KeyError, UnicodeError):
        # The host treats every nonzero exit as refusal; omit input contents.
        print("Compatible migration classification refused: invalid history or review data.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
