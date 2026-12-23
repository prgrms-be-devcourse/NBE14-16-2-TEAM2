import subprocess
import tempfile
import unittest
from pathlib import Path

import check_setup_only as c


class SetupOnly(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.git("init", "-q")
        self.git("config", "user.name", "Test")
        self.git("config", "user.email", "test@example.invalid")
        self.write("CONTRIBUTING.md", "base")
        self.base = self.commit()

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, stderr=subprocess.PIPE)

    def write(self, path, content):
        p = self.root / path
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(content, encoding="utf-8")

    def commit(self):
        self.git("add", "-A")
        self.git("commit", "-qm", "test")
        return self.git("rev-parse", "HEAD").decode().strip()

    def test_setup_only(self):
        self.write("CONTRIBUTING.md", "updated")
        self.write(".github/scripts/jira_sync.py", "new")
        self.commit()
        self.assertEqual(c.check_setup_only(self.base, self.root),
                         {"CONTRIBUTING.md", ".github/scripts/jira_sync.py"})

    def test_product_change_rejected(self):
        self.write("app/index.ts", "new")
        self.commit()
        with self.assertRaisesRegex(ValueError, "allowlisted"):
            c.check_setup_only(self.base, self.root)

    def test_backend_addition_cannot_use_setup_path(self):
        self.write("backend/gradlew", "new")
        self.commit()
        with self.assertRaisesRegex(ValueError, "Gradle build"):
            c.check_setup_only(self.base, self.root)

    def test_backend_removal_cannot_use_setup_path(self):
        self.write("backend/gradlew", "existing")
        base = self.commit()
        self.git("rm", "backend/gradlew")
        self.write("CONTRIBUTING.md", "updated")
        self.commit()
        with self.assertRaisesRegex(ValueError, "Gradle build"):
            c.check_setup_only(base, self.root)

    def test_no_changes_rejected(self):
        with self.assertRaises(ValueError):
            c.check_setup_only(self.base, self.root)

    def test_event_base_is_validated(self):
        self.assertEqual(c.base_sha("pull_request", {"pull_request": {"base": {"sha": self.base}}}), self.base)
        self.assertEqual(c.base_sha("push", {"before": self.base}), self.base)
        for event_name, event in [("push", {"before": "0" * 40}), ("push", {"before": self.base, "forced": True}),
                                  ("workflow_dispatch", {}), ("push", {"before": "--evil"})]:
            with self.subTest(event=event), self.assertRaises(ValueError):
                c.base_sha(event_name, event)


if __name__ == "__main__":
    unittest.main()
