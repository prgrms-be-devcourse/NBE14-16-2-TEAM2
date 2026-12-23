"""Fail closed when backend is absent: only known collaboration files may change."""
import json
import os
import re
import subprocess
import sys

SETUP_FILES = frozenset({
    ".editorconfig", ".gitattributes", ".gitignore",
    ".github/ISSUE_TEMPLATE/bug.md", ".github/ISSUE_TEMPLATE/config.yml",
    ".github/ISSUE_TEMPLATE/feature.md", ".github/JIRA_AUTOMATION.md",
    ".github/JIRA_SMOKE_TEST.md", ".github/labeler.yml",
    ".github/pull_request_template.md", ".github/scripts/jira_sync.py",
    ".github/scripts/test_jira_sync.py", ".github/scripts/check_setup_only.py",
    ".github/scripts/test_check_setup_only.py",
    ".github/workflows/backend-ci.yml", ".github/workflows/jira-checks.yml",
    ".github/workflows/jira-sync.yml", ".github/workflows/pr-labeler.yml",
    ".husky/commit-msg", "CONTRIBUTING.md", "README.md",
    "commitlint.config.mjs", "package.json", "package-lock.json",
    "scripts/commitlint.test.mjs",
})


def base_sha(event_name, event):
    if event_name == "pull_request":
        sha = event["pull_request"]["base"]["sha"]
    elif event_name == "push" and not any(event.get(k) for k in ("created", "deleted", "forced")):
        sha = event["before"]
    else:
        raise ValueError("Unsupported setup-only event")
    if not isinstance(sha, str) or not re.fullmatch(r"[0-9a-f]{40}", sha) or sha == "0" * 40:
        raise ValueError("Invalid base SHA")
    return sha


def git(*args, cwd=None):
    return subprocess.check_output(["git", *args], cwd=cwd)


def check_setup_only(base, cwd=None):
    # Verify both snapshots: removing backend must never turn off its required build.
    for ref in (base, "HEAD"):
        if git("ls-tree", "--name-only", ref, "--", "backend", cwd=cwd):
            raise ValueError("Backend exists in base or head; Gradle build is required")
    paths = git("diff", "--name-only", "--no-renames", "-z", base, "HEAD", "--", cwd=cwd)
    changed = {os.fsdecode(p) for p in paths.split(b"\0") if p}
    if not changed or not changed <= SETUP_FILES:
        raise ValueError("No backend: only allowlisted collaboration-file changes are permitted")
    return changed


if __name__ == "__main__":
    try:
        with open(os.environ["GITHUB_EVENT_PATH"], encoding="utf-8") as f:
            event = json.load(f)
        check_setup_only(base_sha(os.environ["GITHUB_EVENT_NAME"], event))
        print("Setup-only change verified; running collaboration tests (no backend exists yet)")
    except (ValueError, KeyError, TypeError, OSError, subprocess.CalledProcessError) as exc:
        print(f"Setup-only check failed: {exc}", file=sys.stderr)
        sys.exit(1)
