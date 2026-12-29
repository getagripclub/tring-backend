#!/usr/bin/env python3
"""Operator-only approval validation; install this trusted helper with the host runner."""
import hashlib
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys

PHASE_ONE = '7007c462c1532fd7dfe72ef9db9980c950c86ca8'
MIGRATIONS = (
    "src/main/resources/db/migration/V13__current_account_withdrawal.sql",
    "src/main/resources/db/migration/V14__dday_row_level_security.sql",
)
ALLOWED_GUARDED = {*MIGRATIONS, "src/main/kotlin/club/getagrip/tring/database/DatabaseMigration.kt"}
GUARDED = (
    "src/main/resources", "src/main/kotlin/club/getagrip/dday/time", "src/main/kotlin/club/getagrip/tring/time",
    "src/main/kotlin/club/getagrip/tring/database", "compose.yml", "compose.pg-cron.yml", "Dockerfile.postgres-cron",
    "scripts/provision-db-roles.sql", "scripts/provision-db-roles.sh", "scripts/provision-refresh-token-cron.sql",
)


def secure_path(path, *, directory=False):
    metadata = path.lstat()
    kind = stat.S_ISDIR if directory else stat.S_ISREG
    expected_mode = 0o700 if directory else 0o600
    if not kind(metadata.st_mode) or metadata.st_uid != 0 or stat.S_IMODE(metadata.st_mode) != expected_mode:
        raise ValueError("approval must be root-owned, non-symlink and mode 0700 directory / 0600 file")


def git_bytes(repo, *args):
    return subprocess.check_output(["git", "-C", str(repo), *args])


def validate(approval_dir, current, target, standby, repo):
    if not all(re.fullmatch("[0-9a-f]{40}", value) for value in (current, target, standby)) or current == target:
        raise ValueError("invalid reviewed revisions")
    secure_path(approval_dir, directory=True)
    plan_path = approval_dir / (target + ".json")
    secure_path(plan_path)
    plan = json.loads(plan_path.read_text(encoding="utf-8"))
    if set(plan) != {"current", "target", "standby", "ci_run", "restore_evidence", "changed_paths", "sql_sha256"}:
        raise ValueError("unexpected plan fields")
    if (plan["current"], plan["target"], plan["standby"]) != (current, target, standby):
        raise ValueError("approval revision mismatch")
    # Phase one is the reviewed minimum RLS-compatible code. Exact standby is
    # separately attested, and both slot revisions must be on the approved history.
    for slot in (current, standby):
        git_bytes(repo, "merge-base", "--is-ancestor", PHASE_ONE, slot)
        git_bytes(repo, "merge-base", "--is-ancestor", slot, target)
    if not re.fullmatch("[0-9]+", str(plan["ci_run"])):
        raise ValueError("CI attestation missing")
    evidence = plan["restore_evidence"]
    if not isinstance(evidence, dict) or set(evidence) != {
        "backup_id", "archive_sha256", "aggregate_sha256", "restored_at_utc", "keyring_present", "offsite_status"
    }:
        raise ValueError("structured restoration evidence required")
    if not re.fullmatch(r"rls-preflight-[0-9]{8}T[0-9]{6}Z-[0-9a-f]{12}", evidence["backup_id"]):
        raise ValueError("invalid preflight backup identifier")
    if not all(re.fullmatch("[0-9a-f]{64}", evidence[key]) for key in ("archive_sha256", "aggregate_sha256")):
        raise ValueError("backup archive or aggregate digest missing")
    restored = datetime.strptime(evidence["restored_at_utc"], "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    age = datetime.now(timezone.utc) - restored
    if not timedelta(0) <= age <= timedelta(hours=2) or evidence["keyring_present"] is not True:
        raise ValueError("fresh restore and keyring evidence required")
    if evidence["offsite_status"] not in ("verified", "explicit-risk-accepted"):
        raise ValueError("offsite backup or explicitly accepted risk required")
    actual = set(git_bytes(repo, "diff", "--name-only", "--no-renames", current, target, "--").decode().splitlines())
    declared = plan["changed_paths"]
    if not isinstance(declared, list) or any(not isinstance(path, str) for path in declared) or len(declared) != len(set(declared)):
        raise ValueError("invalid exact path allowlist")
    if actual != set(declared):
        raise ValueError("changed paths differ from operator-approved list")
    actual_guarded = {p for p in actual if any(p == root or p.startswith(root + "/") for root in GUARDED)}
    if actual_guarded != ALLOWED_GUARDED:
        raise ValueError("reviewed RLS operation cannot change other protected paths")
    hashes = plan["sql_sha256"]
    if set(hashes) != set(MIGRATIONS):
        raise ValueError("migration allowlist mismatch")
    for path in MIGRATIONS:
        if not re.fullmatch("[0-9a-f]{64}", hashes[path]) or hashlib.sha256(git_bytes(repo, "show", target + ":" + path)).hexdigest() != hashes[path]:
            raise ValueError("reviewed migration checksum mismatch")


if __name__ == "__main__":
    try:
        if len(sys.argv) != 6:
            raise ValueError("expected approval dir, current SHA, target SHA, standby SHA and trusted clone")
        validate(Path(sys.argv[1]), sys.argv[2], sys.argv[3], sys.argv[4], Path(sys.argv[5]))
    except (ValueError, OSError, TypeError, subprocess.CalledProcessError) as exc:
        print("Reviewed migration authorization refused: " + type(exc).__name__, file=sys.stderr)
        sys.exit(1)
