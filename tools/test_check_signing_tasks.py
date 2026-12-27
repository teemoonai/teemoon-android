#!/usr/bin/env python3
"""Which variants carry the signing check, read from the build's own configuration (Gradle, no device, no network).

    python3 -I tools/test_check_signing_tasks.py

app/build.gradle.kts registers checkSigning<Variant>Apk/Bundle for every release variant and for every variant that
installs as ai.teemoon.dev, debug included (a signing config set on a debug dev build some other way must not put the
app key on the dev id unchecked). This asks Gradle (`help --task`) whether the debug variant's two tasks exist with
-Pteemoon.devId=true (they must) and without it (they must not: a plain debug build is ai.teemoon under the debug key),
and that the release variant's exist either way. A check that exists but never runs checks nothing, so it also asks
Gradle's plan (--dry-run) that packaging the file runs its check (finalizedBy) and that assemble/bundle wait for it.

Where ./gradlew cannot configure the project it is skipped, saying so, on a desk; under CI (the CI environment variable,
as every CI service sets it) that is a FAILURE: a runner that cannot configure the build would otherwise pass this suite
having checked nothing (a re-review, 2026-12-18).
"""
import os, pathlib, re, shutil, subprocess, tempfile, unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
GRADLEW = ROOT / "gradlew"
# the public source tree has no dev build (no app/src/devTools), and the build refuses -Pteemoon.devId=true there
HAS_DEV = (ROOT / "app/src/devTools").is_dir()
needs_dev = unittest.skipUnless(HAS_DEV, "no dev build in this tree")
DEV_ID = (("-Pteemoon.devId=true",),) if HAS_DEV else ()
IN_CI = os.environ.get("CI", "").lower() not in ("", "0", "false", "no")


def registered(task, *props):
    r = subprocess.run([str(GRADLEW), "-q", ":app:help", "--task", task, *props], cwd=ROOT, capture_output=True, text=True)
    out = r.stdout + r.stderr
    if r.returncode == 0 and f":app:{task}" in out:
        return True
    if "not found in" in out:
        return False
    raise AssertionError(f"gradle could not answer for {task} {props}: {out.strip().splitlines()[-5:]}")


def planned(task, *props):
    """The tasks Gradle would run for [task] (a dry run executes nothing), by name."""
    r = subprocess.run([str(GRADLEW), "--dry-run", f":app:{task}", *props], cwd=ROOT, capture_output=True, text=True)
    if r.returncode != 0:
        raise AssertionError(f"gradle could not plan {task} {props}: {(r.stdout + r.stderr).strip().splitlines()[-5:]}")
    return set(re.findall(r"^:app:(\w+) SKIPPED$", r.stdout, re.M))


def _configures():
    try:
        return subprocess.run([str(GRADLEW), "-q", ":app:help"], cwd=ROOT, capture_output=True, timeout=1200).returncode == 0
    except (OSError, subprocess.TimeoutExpired):
        return False


CONFIGURES = GRADLEW.exists() and _configures()


class Gradle(unittest.TestCase):
    def test_gradle_configures_where_ci_runs_this(self):
        if not CONFIGURES and IN_CI:
            self.fail("./gradlew cannot configure the project on this CI runner: the signing tasks were not checked")


@unittest.skipUnless(CONFIGURES, "./gradlew cannot configure the project here (a failure under CI: see Gradle above)")
class SigningTasks(unittest.TestCase):
    @needs_dev
    def test_a_debug_build_installed_as_the_dev_app_is_checked(self):
        for kind in ("Apk", "Bundle"):
            self.assertTrue(registered(f"checkSigningDebug{kind}", "-Pteemoon.devId=true"), kind)

    def test_a_plain_debug_build_is_not(self):
        for kind in ("Apk", "Bundle"):
            self.assertFalse(registered(f"checkSigningDebug{kind}"), kind)

    def test_every_release_is_checked(self):
        for props in ((), *DEV_ID):
            for kind in ("Apk", "Bundle"):
                self.assertTrue(registered(f"checkSigningRelease{kind}", *props), (kind, props))

    def test_the_check_runs_when_the_file_is_packaged(self):
        # the packaging task alone (an install, an IDE run) is finalized by its check; assemble/bundle depend on it
        for build, props in (("Release", ()), *[(b, p) for p in DEV_ID for b in ("Debug", "Release")]):
            self.assertIn(f"checkSigning{build}Apk", planned(f"package{build}", *props), (build, props))
            self.assertIn(f"checkSigning{build}Bundle", planned(f"sign{build}Bundle", *props), (build, props))
            self.assertIn(f"checkSigning{build}Apk", planned(f"assemble{build}", *props), (build, props))
            self.assertIn(f"checkSigning{build}Bundle", planned(f"bundle{build}", *props), (build, props))


def _throwaway_dev_env():
    """A dev keystore made here, outside the repository; the machine's own release and dev properties are not read."""
    keytool = shutil.which("keytool")
    if not keytool:
        return None
    d = pathlib.Path(tempfile.mkdtemp())
    subprocess.run([keytool, "-genkeypair", "-keystore", str(d / "dev.p12"), "-storetype", "PKCS12", "-storepass", "test-only",
                    "-alias", "teemoon-dev", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=test dev", "-validity", "2"],
                   check=True, capture_output=True)
    return dict(os.environ, TEEMOON_RELEASE_PROPS=str(d / "none"), TEEMOON_DEV_PROPS=str(d / "none"),
                TEEMOON_DEV_KEYSTORE=str(d / "dev.p12"), TEEMOON_DEV_KEYSTORE_PASSWORD="test-only")


@needs_dev
@unittest.skipUnless(CONFIGURES, "./gradlew cannot configure the project here (a failure under CI: see Gradle above)")
class DevIdTakesTheDevKey(unittest.TestCase):
    """Asked of Gradle (signingReport): the debug dev build and its androidTest APK take the dev key's signing config. The
    check itself passes the dev key and refuses the debug key on the dev id: tools/test_check_signing.py."""

    @classmethod
    def setUpClass(cls):
        cls.env = _throwaway_dev_env()
        if cls.env is None:
            raise unittest.SkipTest("no keytool to make a throwaway dev keystore")

    def configs(self, *props):
        r = subprocess.run([str(GRADLEW), "-q", ":app:signingReport", *props], cwd=ROOT, capture_output=True, text=True, env=self.env)
        self.assertEqual(0, r.returncode, (r.stdout + r.stderr)[-2000:])
        return dict(re.findall(r"^Variant: (\w+)\nConfig: (\w+)", r.stdout, re.M))

    def test_the_dev_id_debug_build_takes_the_dev_key_only_when_asked(self):
        got = self.configs("-Pteemoon.devId=true", "-Pteemoon.signWith=dev")
        self.assertEqual("dev", got.get("debug"), got)
        self.assertEqual("dev", got.get("debugAndroidTest"), got)
        # without the flag it is the debug key, which checkSigningDebugApk refuses on the dev id
        self.assertEqual("debug", self.configs("-Pteemoon.devId=true").get("debug"))
        # the e2e app is not the dev id: it keeps the debug key
        self.assertEqual("debug", self.configs("-Pteemoon.e2eId=true").get("debug"))


if __name__ == "__main__":
    unittest.main()
