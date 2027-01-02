#!/usr/bin/env python3
"""sdk_import.py: the named commit passes; another commit, a changed or added file, and a missing checkout fail."""
import pathlib
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import sdk_import as s  # noqa: E402

AS = ["-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "core.hooksPath=/dev/null", "-c", "protocol.file.allow=always"]


def run(repo, *args):
    subprocess.run(["git", "-C", str(repo), *AS, *args], check=True, capture_output=True)


class SdkImportTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        sdk, self.app = pathlib.Path(tmp.name, "sdk"), pathlib.Path(tmp.name, "app")
        for repo in (sdk, self.app):
            subprocess.run(["git", "init", "-q", str(repo)], check=True)
        (sdk / "A.kt").write_text("a")
        (sdk / ".gitignore").write_text("build/\n")
        run(sdk, "add", "-A")
        run(sdk, "commit", "-qm", "x")
        run(self.app, "submodule", "add", "-q", str(sdk), s.SDK)
        run(self.app, "commit", "-qm", "x")
        self.sdk = self.app / s.SDK

    def found(self):
        return len(s.findings(self.app))

    def test_the_named_commit_passes(self):
        self.assertEqual([], s.findings(self.app))

    def test_another_commit_fails(self):
        run(self.sdk, "commit", "-q", "--allow-empty", "-m", "y")
        self.assertEqual(1, self.found())

    def test_a_changed_an_added_and_an_ignored_file_fail(self):
        (self.sdk / "A.kt").write_text("patched")
        (self.sdk / "B.kt").write_text("b")
        (self.sdk / "build").mkdir()
        (self.sdk / "build/C.kt").write_text("c")
        self.assertEqual(3, self.found())

    def test_a_source_beside_it_fails(self):
        beside = self.app / "nearai-sdk/src/main/kotlin/X.kt"
        beside.parent.mkdir(parents=True)
        beside.write_text("x")
        self.assertEqual(1, self.found())

    def test_an_empty_checkout_fails(self):
        run(self.app, "submodule", "-q", "deinit", "-f", s.SDK)
        self.assertEqual(1, self.found())


if __name__ == "__main__":
    unittest.main()
