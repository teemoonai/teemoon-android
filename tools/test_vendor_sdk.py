#!/usr/bin/env python3
"""vendor_sdk.py: a copy of the named commit passes; a changed, missing or added file fails. python3 -I tools/test_vendor_sdk.py"""
import pathlib
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import vendor_sdk as v  # noqa: E402


def commit(repo):
    for args in (["add", "-A"], ["-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "core.hooksPath=/dev/null", "commit", "-qm", "x"]):
        subprocess.run(["git", "-C", str(repo), *args], check=True)


class VendorSdkTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.sdk, self.app = pathlib.Path(self.tmp.name, "sdk"), pathlib.Path(self.tmp.name, "app")
        for repo in (self.sdk, self.app):
            subprocess.run(["git", "init", "-q", str(repo)], check=True)
        for path in v.PATHS:
            file = self.sdk / path if pathlib.Path(path).suffix or path.endswith(("LICENSE", "NOTICES")) else self.sdk / path / "a.txt"
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(path)
        (self.sdk / "not-taken.md").write_text("no")
        commit(self.sdk)
        v.take(self.sdk, "HEAD", self.app)
        commit(self.app)

    def found(self, change):
        change(self.app / v.COPY)
        commit(self.app)
        return v.findings(self.app)

    def test_the_commit_itself_passes_without_what_is_not_taken(self):
        self.assertEqual([], v.findings(self.app))
        self.assertFalse((self.app / v.COPY / "not-taken.md").exists())

    def test_a_changed_byte_fails(self):
        self.assertIn("kotlin is not the SDK's", self.found(lambda copy: (copy / "kotlin/a.txt").write_text("patched"))[0])

    def test_a_file_added_inside_or_beside_fails(self):
        self.assertEqual(1, len(self.found(lambda copy: (copy / "kotlin/new.kt").write_text("x"))))
        self.assertEqual(2, len(self.found(lambda copy: (copy / "beside.txt").write_text("x"))))

    def test_a_missing_path_fails(self):
        self.assertIn("missing", self.found(lambda copy: (copy / "LICENSE").unlink())[0])

    def test_a_file_changed_on_disk_or_ignored_fails(self):
        (self.app / ".gitignore").write_text("build/\n")
        commit(self.app)
        hidden = self.app / v.COPY / "kotlin/build/X.kt"
        hidden.parent.mkdir()
        hidden.write_text("x")
        (self.app / v.COPY / "LICENSE").write_text("patched")
        self.assertEqual(2, len(v.findings(self.app)))

    def test_a_source_beside_the_copy_fails(self):
        for path in ("sigstore/src/main/kotlin/X.kt", "nearai-sdk/src/main/resources/x.json", "nearai-verifier-android/src/release/kotlin/X.kt", "sigstore/src/test/kotlin/XTest.kt"):
            (self.app / path).parent.mkdir(parents=True)
            (self.app / path).write_text("x")
        self.assertEqual(3, len([line for line in v.findings(self.app) if "beside the copy" in line]))

    def test_a_record_edited_with_the_copy_fails_against_the_sdk(self):
        self.assertEqual([], v.findings(self.app, sdk=self.sdk))
        copy = self.app / v.COPY / "LICENSE"
        copy.write_text("patched")
        record = self.app / v.RECORD
        was = v.git(self.sdk, "rev-parse", "HEAD:LICENSE").decode().strip()
        record.write_text(record.read_text().replace(was, v.git(self.app, "hash-object", str(copy)).decode().strip()))
        commit(self.app)
        self.assertEqual([], v.findings(self.app))
        self.assertEqual(1, len(v.findings(self.app, sdk=self.sdk)))


if __name__ == "__main__":
    unittest.main()
