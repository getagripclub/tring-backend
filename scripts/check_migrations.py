#!/usr/bin/env python3
"""Fail a PR that edits applied Flyway migrations or changes the schema without a new one."""

from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MIGRATION_DIR = "src/main/resources/db/migration"
APPLIED_JAVA = "src/main/kotlin/club/getagrip/dday/time/UtcTimestampMigration.kt"
VERSION_RE = re.compile(r"^V(\d+)__.+")
JAVA_VERSION_RE = re.compile(r"""fromVersion\(\s*["'](\d+)["']\s*\)""")
DATA_CLASS_RE = re.compile(
    r"^(?:public |internal |private )?data class (\w+)\s*\(",
    re.M,
)
PROP_RE = re.compile(r"\bval\s+(\w+)\s*:\s*([^=,\n]+)")
DDL_RE = re.compile(
    r"\b(?:CREATE|ALTER|DROP)\s+TABLE\b|\bADD\s+COLUMN\b|\bDROP\s+COLUMN\b",
    re.IGNORECASE,
)
JPA_RE = re.compile(r"import (?:jakarta|javax)\.persistence\.|@(?:Entity|Table|Column)\b")


def git(*args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True)


def git_bytes(ref: str, path: str) -> bytes | None:
    completed = subprocess.run(
        ["git", "show", f"{ref}:{path}"],
        cwd=ROOT,
        check=False,
        capture_output=True,
    )
    if completed.returncode != 0:
        return None
    return completed.stdout


def list_base_files(ref: str) -> list[str]:
    return [line for line in git("ls-tree", "-r", "--name-only", ref).splitlines() if line]


def read_head(path: str) -> bytes | None:
    file = ROOT / path
    if not file.is_file():
        return None
    return file.read_bytes()


def kotlin_files(ref: str | None) -> dict[str, str]:
    files: dict[str, str] = {}
    if ref is None:
        for path in (ROOT / "src/main/kotlin").rglob("*.kt"):
            files[str(path.relative_to(ROOT))] = path.read_text(encoding="utf-8")
        return files
    for path in list_base_files(ref):
        if path.startswith("src/main/kotlin/") and path.endswith(".kt"):
            blob = git_bytes(ref, path)
            if blob is not None:
                files[path] = blob.decode("utf-8")
    return files


def constructor_body(text: str, start: int) -> str:
    depth = 0
    for index in range(start, len(text)):
        char = text[index]
        if char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
            if depth == 0:
                return text[start + 1 : index]
    return ""


def properties(ctor: str) -> tuple[str, ...]:
    found: list[str] = []
    for match in PROP_RE.finditer(ctor):
        name = match.group(1)
        kind = " ".join(match.group(2).split())
        found.append(f"{name}:{kind}")
    return tuple(found)


def signatures(files: dict[str, str]) -> dict[str, tuple[str, ...]]:
    found: dict[str, tuple[str, ...]] = {}
    for text in files.values():
        for match in DATA_CLASS_RE.finditer(text):
            name = match.group(1)
            paren = text.find("(", match.end() - 1)
            props = properties(constructor_body(text, paren))
            if name not in found or len(props) > len(found[name]):
                found[name] = props
    return found


def domain_names(files: dict[str, str]) -> set[str]:
    names: set[str] = set()
    for path, text in files.items():
        if "/domain/" not in path:
            continue
        names.update(match.group(1) for match in DATA_CLASS_RE.finditer(text))
    return names


def migration_versions(ref: str | None) -> dict[int, str]:
    versions: dict[int, str] = {}
    if ref is None:
        directory = ROOT / MIGRATION_DIR
        paths = [str(path.relative_to(ROOT)) for path in directory.glob("V*")] if directory.is_dir() else []
        java_paths = [
            path
            for path, text in kotlin_files(None).items()
            if JAVA_VERSION_RE.search(text)
        ]
    else:
        paths = [path for path in list_base_files(ref) if path.startswith(MIGRATION_DIR + "/")]
        java_paths = [path for path, text in kotlin_files(ref).items() if JAVA_VERSION_RE.search(text)]
    for path in paths:
        match = VERSION_RE.match(Path(path).name)
        if not match:
            raise SystemExit(f"migration file name is not versioned: {path}")
        version = int(match.group(1))
        if version in versions:
            raise SystemExit(f"duplicate migration version {version}: {versions[version]} and {path}")
        versions[version] = path
    for path in java_paths:
        text = (ROOT / path).read_text(encoding="utf-8") if ref is None else kotlin_files(ref)[path]
        for match in JAVA_VERSION_RE.finditer(text):
            version = int(match.group(1))
            if version in versions and versions[version] != path:
                raise SystemExit(f"duplicate migration version {version}: {versions[version]} and {path}")
            versions.setdefault(version, path)
    return versions


def added_diff(base: str) -> str:
    completed = subprocess.run(
        ["git", "diff", "--unified=0", base, "--", "src/main/kotlin"],
        cwd=ROOT,
        check=False,
        capture_output=True,
        text=True,
    )
    if completed.returncode != 0:
        raise SystemExit(completed.stderr.strip() or "git diff failed")
    return "\n".join(line[1:] for line in completed.stdout.splitlines() if line.startswith("+") and not line.startswith("+++"))


def schema_changed(base: str) -> list[str]:
    reasons: list[str] = []
    base_files = kotlin_files(base)
    head_files = kotlin_files(None)
    base_sigs = signatures(base_files)
    head_sigs = signatures(head_files)
    tracked = {
        "StoredUser",
        "StoredSocialAccount",
        "RefreshTokenRow",
        "StoredDday",
        "KoreanHoliday",
    }
    tracked.update(domain_names(base_files))
    tracked.update(domain_names(head_files))
    for name in sorted(tracked):
        if base_sigs.get(name) != head_sigs.get(name):
            reasons.append(
                f"stored model {name} changed ({base_sigs.get(name)} -> {head_sigs.get(name)})",
            )
    added = added_diff(base)
    if DDL_RE.search(added):
        reasons.append("schema DDL was added under src/main/kotlin")
    if JPA_RE.search(added):
        reasons.append("JPA mapping annotations were added")
    return reasons


def check_applied(base: str) -> list[str]:
    errors: list[str] = []
    base_paths = [path for path in list_base_files(base) if path.startswith(MIGRATION_DIR + "/")]
    if APPLIED_JAVA in list_base_files(base):
        base_paths.append(APPLIED_JAVA)
    for path in base_paths:
        before = git_bytes(base, path)
        after = read_head(path)
        if before != after:
            errors.append(f"applied migration was edited: {path}")
    return errors


def check_versions(base: str) -> list[str]:
    errors: list[str] = []
    base_versions = migration_versions(base)
    head_versions = migration_versions(None)
    if not base_versions:
        errors.append("base branch has no Flyway versions")
        return errors
    highest = max(base_versions)
    expected = set(base_versions)
    extra = sorted(set(head_versions) - expected)
    for offset, version in enumerate(extra, start=1):
        if version != highest + offset:
            errors.append(
                f"new migration versions must continue at V{highest + 1} without gaps, found V{version}",
            )
            break
    missing = sorted(set(base_versions) - set(head_versions))
    for version in missing:
        errors.append(f"migration V{version} was removed")
    return errors


def main() -> int:
    base = sys.argv[1] if len(sys.argv) > 1 else "main"
    subprocess.run(["git", "rev-parse", "--verify", base], cwd=ROOT, check=True, capture_output=True)
    errors = check_applied(base) + check_versions(base)
    reasons = schema_changed(base)
    base_versions = migration_versions(base)
    head_versions = migration_versions(None)
    new_versions = sorted(set(head_versions) - set(base_versions))
    if reasons and not new_versions:
        errors.append("schema changed without a new versioned migration:")
        errors.extend(f"  - {reason}" for reason in reasons)
    if errors:
        print("Migration check failed:", file=sys.stderr)
        for error in errors:
            print(f"- {error}", file=sys.stderr)
        return 1
    print("Migration check passed.")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except subprocess.CalledProcessError as ex:
        message = ex.stderr.decode() if isinstance(ex.stderr, bytes) else (ex.stderr or "")
        print(message.strip() or "git command failed", file=sys.stderr)
        raise SystemExit(1) from ex
