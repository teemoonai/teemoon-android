#!/usr/bin/env python3
"""Offline checks for check_signing.py: no Gradle, no network. Keys are made here, per run, with the JDK's keytool.

    python3 -I tools/test_check_signing.py     (or: python3 -I -m pytest tools/test_check_signing.py)

The rule (the maintainer's call, 2026-12-18): the app key never signs anything installed as ai.teemoon.dev, and the dev
key never signs anything else. The pure verdict is checked on fingerprints; the artifact reader on real signatures (an
APK signed by apksigner, a bundle by jarsigner) made from throwaway keys. The signature cases need the SDK's apksigner
and the JDK's keytool / jarsigner and are skipped, saying so, where those are missing.
"""
import json, os, pathlib, shutil, subprocess, sys, tempfile, unittest, zipfile

TOOLS = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
import check_signing as cs  # noqa: E402

APP = "aa" * 32
UPLOAD = "bb" * 32
DEV = "cc" * 32
DEBUG = "dd" * 32
APP_KEY, DEV_KEY, OTHER_KEY = "a1" * 32, "c1" * 32, "e1" * 32


class Verdict(unittest.TestCase):
    app = cs.Keys([APP, UPLOAD], [APP_KEY])
    dev = cs.Keys([DEV], [DEV_KEY])

    def v(self, app_id, signers, app=None, dev=None):
        signers = [s if isinstance(s, tuple) else (s, OTHER_KEY) for s in signers]
        return cs.verdict(app_id, signers, app or self.app, dev or self.dev)

    def test_the_store_build_under_the_app_or_upload_key_passes(self):
        self.assertEqual([], self.v("ai.teemoon", [APP]))
        self.assertEqual([], self.v("ai.teemoon", [UPLOAD]))

    def test_the_dev_app_under_the_dev_key_passes(self):
        self.assertEqual([], self.v("ai.teemoon.dev", [DEV]))

    def test_the_app_key_on_the_dev_id_fails(self):
        for key in (APP, UPLOAD):
            got = self.v("ai.teemoon.dev", [key])
            self.assertEqual(1, len(got), got)
            self.assertIn("app key", got[0])

    def test_the_dev_key_on_any_other_id_fails(self):
        for app_id in ("ai.teemoon", "ai.teemoon.e2e", "ai.teemoon.benchmark"):
            got = self.v(app_id, [DEV])
            self.assertEqual(1, len(got), (app_id, got))
            self.assertIn("dev key", got[0])

    def test_a_key_is_matched_by_its_public_key_under_any_certificate(self):
        # the app's private key under a fresh self-signed certificate: another cert digest, the same public key
        got = self.v("ai.teemoon.dev", [("ee" * 32, APP_KEY)])
        self.assertTrue(any("app key" in f for f in got), got)
        got = self.v("ai.teemoon", [("ee" * 32, DEV_KEY)])
        self.assertTrue(any("dev key" in f for f in got), got)
        # and as the "dev key": same public key, another certificate
        got = self.v("ai.teemoon.dev", [DEV], dev=cs.Keys(["ee" * 32], [APP_KEY]))
        self.assertTrue(any("same key" in f for f in got), got)

    def test_the_app_key_on_the_dev_id_has_no_exception_left(self):
        # the move to the dev key was made (docs/DEV_BACKUP.md): the verdict takes no move flag, and the app-signing key,
        # by its certificate or by its public key under another one, is refused on the dev id like the upload key
        self.assertNotIn("allow_move", cs.verdict.__code__.co_varnames)
        self.assertFalse(hasattr(cs, "move_open") or hasattr(cs, "one_move_build"))
        for signer in ((APP, OTHER_KEY), ("ee" * 32, APP_KEY), (UPLOAD, OTHER_KEY)):
            got = self.v("ai.teemoon.dev", [signer])
            self.assertEqual(1, len(got), (signer, got))
            self.assertIn("is signed with the app key", got[0])

    def test_unsigned_and_other_keys_pass(self):
        self.assertEqual([], self.v("ai.teemoon.dev", []))
        self.assertEqual([], self.v("ai.teemoon", [DEBUG]))
        self.assertEqual([], self.v("ai.teemoon.dev", [DEBUG]))

    def test_one_key_named_both_app_and_dev_fails_everywhere(self):
        # a dev keystore entry that points at the app keystore: refused whatever is built
        for app_id in ("ai.teemoon", "ai.teemoon.dev"):
            got = cs.verdict(app_id, [(APP, APP_KEY)], cs.Keys([APP]), cs.Keys([APP]))
            self.assertTrue(any("same key" in f for f in got), (app_id, got))

    def test_fingerprints_compare_in_any_spelling(self):
        colons = ":".join(APP[i:i + 2] for i in range(0, 64, 2)).upper()
        self.assertTrue(self.v("ai.teemoon.dev", [colons]))
        self.assertEqual(APP, cs.norm(colons))


class ApksignerOutput(unittest.TestCase):
    """The signer lines of `apksigner verify -v --print-certs`, as build-tools 36 and 37 write them."""

    def test_both_spellings_pair_a_certificate_with_its_key(self):
        v36 = ("Verifies\nNumber of signers: 1\nSigner #1 certificate DN: CN=x\n"
               f"Signer #1 certificate SHA-256 digest: {APP}\nSigner #1 certificate SHA-1 digest: 0e51\n"
               f"Signer #1 key algorithm: EC\nSigner #1 public key SHA-256 digest: {APP_KEY}\n")
        v37 = (f"V2 Signer: certificate DN: CN=x\nV2 Signer: certificate SHA-256 digest: {DEV}\n"
               f"V2 Signer: public key SHA-256 digest: {DEV_KEY}\n"
               f"Source Stamp Signer: certificate SHA-256 digest: {DEBUG}\nSource Stamp Signer: public key SHA-256 digest: {OTHER_KEY}\n")
        self.assertEqual([(APP, APP_KEY)], cs.apksigner_signers(v36))
        self.assertEqual([(DEV, DEV_KEY)], cs.apksigner_signers(v37))

    def test_a_certificate_without_its_key_fails_loud(self):
        with self.assertRaises(ValueError):
            cs.apksigner_signers(f"Signer #1 certificate SHA-256 digest: {APP}\n")


class Pins(unittest.TestCase):
    """tools/signing_pins.json: read on every run, whatever keystores the machine has."""

    def test_the_pins_hold_the_published_app_key(self):
        pins = cs.load_pins()
        keys = pins.app
        # README.md's fingerprint, as published
        published = "8A:20:9E:D1:B6:94:AA:B9:B4:8E:1F:C2:10:C0:79:FB:12:44:C1:63:D5:8D:BB:9C:50:58:A8:E0:64:B7:4C:A8"
        self.assertTrue(keys.holds(published))
        # the upload key, known by the tail the release record holds
        self.assertTrue(keys.holds("00" * 27 + "17da14b6c7"))
        self.assertFalse(keys.holds(DEV))
        # the roles stay apart
        self.assertTrue(pins.app_signing.holds(published))
        self.assertFalse(pins.app_signing.holds("00" * 27 + "17da14b6c7"))
        self.assertTrue(pins.upload.holds("00" * 27 + "17da14b6c7"))

    def test_with_no_release_properties_the_app_key_is_still_known(self):
        # the build passes no --app-cert when ~/.teemoon-release is absent: the pins alone catch the app key
        pinned = cs.load_pins().app
        published = "8a209ed1b694aab9b48e1fc210c079fb1244c163d58dbb9c5058a8e064b74ca8"
        got = cs.verdict("ai.teemoon.dev", [(published, OTHER_KEY)], pinned, cs.Keys([published]))
        self.assertTrue(any("same key" in f for f in got), got)
        self.assertTrue(any("app key" in f for f in got), got)

    def test_a_pins_file_that_does_not_read_fails_loud(self):
        bad = pathlib.Path(tempfile.mkdtemp()) / "pins.json"
        bad.write_text("{}")
        with self.assertRaises(SystemExit):
            cs.load_pins(bad)
        # a role this checker does not know is not skipped
        bad.write_text(json.dumps({"keys": [{"role": "app-signing", "certSha256": APP},
                                                                                 {"role": "staging", "certSha256": DEV}]}))
        with self.assertRaises(SystemExit):
            cs.load_pins(bad)

    def test_a_pin_of_the_wrong_shape_fails_loud(self):
        # a 63-digit pin matches nothing and would pass silently; a number is no pin; a short tail matches too much
        ok = {"role": "app-signing", "certSha256": APP}
        for bad in ({"role": "upload", "certSha256": UPLOAD[:63]}, {"role": "upload", "certSha256": UPLOAD + "0"},
                    {"role": "upload", "certSha256": 123}, {"role": "upload", "publicKeySha256": ["b1" * 32]},
                    {"role": "upload", "certSha256": UPLOAD.upper()}, {"role": "upload", "certSha256": "bb:" * 31 + "bb"},
                    {"role": "upload", "certSha256": "zz" * 32}, {"role": "upload", "certSha256Suffix": "17da14b6c"},
                    {"role": "upload", "certSha256Suffix": "17DA14B6C7"}, {"role": "upload", "certSha256Suffix": 1712345678901},
                    {"role": "upload", "publicKeySha256": "b1" * 31}):
            with self.assertRaises(SystemExit, msg=bad) as e:
                cs.load_pins(_pins_file([ok, bad]))
            self.assertIn("FAIL", str(e.exception.code))
        # null, absent, and the right shapes read
        pins = cs.load_pins(_pins_file([ok, {"role": "upload", "certSha256": None, "publicKeySha256": "b1" * 32, "certSha256Suffix": "17da14b6c7"},
                                        {"role": "dev", "certSha256": None, "publicKeySha256": None}]))
        self.assertTrue(pins.upload.holds("00" * 27 + "17da14b6c7"))

    def test_the_repository_pins_name_the_dev_key(self):
        # the dev key, from check_signing.py --describe on the first dev-signed APK (the move, 2026-12-19)
        data = json.loads(cs.PINS.read_text())
        self.assertNotIn("devKeyMoveLastDay", data, "the move's window went with the move")
        dev = cs.load_pins().dev
        self.assertEqual({"efbd87b6afcdf35cd82777ea401261809fd6f05d75b83f6d2b7eda9ec67df405"}, dev.certs)
        self.assertEqual({"24bdebfdf13dd7cb49c88a8c41bcfd35314ebfabd18ad53e4cbc9dc9d9b701c5"}, dev.pubkeys)
        # not the app key under either digest
        self.assertFalse(cs.load_pins().app.holds(*next(iter(zip(dev.certs, dev.pubkeys)))))

    def test_the_repository_dev_pin_is_committed(self):
        # a headless build pin-checks a keystore it cannot open against the COMMITTED pins: they must hold the dev key
        committed = cs.committed_pins()
        if committed is None:
            self.skipTest("tools/signing_pins.json is not in a git checkout here")
        self.assertTrue(committed.dev_pinned)


def _pins_file(keys):
    f = pathlib.Path(tempfile.mkdtemp()) / "signing_pins.json"
    f.write_text(json.dumps({"keys": keys}))
    return f


def _git(cwd, *args):
    subprocess.run(["git", "-c", "user.name=test", "-c", "user.email=test@invalid", *args], cwd=cwd, check=True, capture_output=True)


def _committed_pins_file(keys, working=None):
    """A pins file in a fresh git repository, [keys] committed at HEAD; [working] (keys) then written over it, uncommitted."""
    f = _pins_file(keys)
    _git(f.parent, "init", "-q"); _git(f.parent, "add", f.name); _git(f.parent, "commit", "-q", "-m", "pins")
    if working is not None:
        f.write_text(json.dumps({"keys": working}))
    return f


class MainReadsThePins(unittest.TestCase):
    """main() as pixel_install.py runs it: no --pins, no --app-cert, no --dev-cert. Only tools/signing_pins.json (the module's
    PINS, read when main runs) knows the keys. The artifact reader is stubbed, so this runs with no SDK."""

    def setUp(self):
        self._pins, self._signers, self._records = cs.PINS, cs.signers, cs.records_dir
        self.found = []
        cs.signers = lambda path, min_sdk, apksigner=None, keytool=None: list(self.found)
        # the default record of a first dev-key build in a scratch directory, never the repository's
        records = pathlib.Path(tempfile.mkdtemp())
        cs.records_dir = lambda: records
        # the artifact the stubbed reader "reads": a file, since a recorded build is known by its bytes
        self.x, self.xab = records / "x.apk", records / "x.aab"
        self.x.write_bytes(b"an apk"); self.xab.write_bytes(b"a bundle")

    def tearDown(self):
        cs.PINS, cs.signers, cs.records_dir = self._pins, self._signers, self._records

    def run_main(self, argv):
        import contextlib, io
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            rc = cs.main(argv)
        return rc, out.getvalue()

    def test_the_app_key_on_the_dev_id_is_refused_from_the_pins_alone(self):
        cs.PINS = _pins_file([{"role": "app-signing", "certSha256": APP, "publicKeySha256": APP_KEY}, {"role": "dev", "certSha256": None}])
        for signer in ((APP, OTHER_KEY), ("ee" * 32, APP_KEY)):
            self.found = [signer]
            rc, out = self.run_main([str(self.x), "--app-id", "ai.teemoon.dev"])
            self.assertEqual(1, rc, out)
            self.assertIn("is signed with the app key", out)
        self.found = [(DEV, DEV_KEY)]
        self.assertEqual(0, self.run_main([str(self.x), "--app-id", "ai.teemoon.dev"])[0])

    def test_the_upload_key_on_the_dev_id_is_refused_and_no_move_flag_is_left(self):
        cs.PINS = _pins_file([{"role": "app-signing", "certSha256": APP, "publicKeySha256": APP_KEY},
                              {"role": "upload", "certSha256": UPLOAD, "publicKeySha256": "b1" * 32}])
        for found in ([(UPLOAD, "b1" * 32)], [(APP, APP_KEY)]):
            self.found = found
            rc, out = self.run_main([str(self.x), "--app-id", "ai.teemoon.dev"])
            self.assertEqual(1, rc, out)
            self.assertIn("is signed with the app key", out)
        # the move flag went with the move: naming it is a usage error, never a pass
        import contextlib, io
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as e:
            cs.main([str(self.x), "--app-id", "ai.teemoon.dev", "--dev-key-move"])
        self.assertEqual(2, e.exception.code)

    def test_the_first_dev_key_build_prints_its_pin_and_a_second_is_refused_until_it_is_pinned(self):
        cs.PINS = _pins_file([{"role": "app-signing", "certSha256": APP}, {"role": "dev", "certSha256": None, "publicKeySha256": None}])
        d = pathlib.Path(tempfile.mkdtemp())
        seen = d / "dev-key-builds.json"
        first, second = d / "first.apk", d / "second.apk"
        first.write_bytes(b"first build"); second.write_bytes(b"second build")
        self.found = [(DEV, DEV_KEY)]
        dev = ["--app-id", "ai.teemoon.dev", "--dev-cert", DEV, "--dev-pubkey", DEV_KEY, "--dev-builds", str(seen)]
        rc, out = self.run_main([str(first)] + dev)
        self.assertEqual(0, rc, out)
        self.assertIn("WARNING: the dev key is not pinned", out)
        self.assertIn(f"certSha256 {DEV}", out)
        self.assertIn(f"publicKeySha256 {DEV_KEY}", out)
        # the same file checked again (pixel_install.py, a rerun of the task) is still the first build
        self.assertEqual(0, self.run_main([str(first)] + dev)[0])
        rc, out = self.run_main([str(second)] + dev)
        self.assertEqual(1, rc, out)
        self.assertIn("pin the dev key", out)
        self.assertIn(f"certSha256 {DEV}", out)
        # pinned and committed: every dev build passes, and nothing is printed for a pin
        cs.PINS = _committed_pins_file([{"role": "app-signing", "certSha256": APP}, {"role": "dev", "certSha256": DEV, "publicKeySha256": DEV_KEY}])
        rc, out = self.run_main([str(second)] + dev)
        self.assertEqual(0, rc, out)
        self.assertNotIn("WARNING", out)
        # a dev-id build the build names no dev key for (a debug build under the debug key) is not a dev-key build
        cs.PINS = _pins_file([{"role": "app-signing", "certSha256": APP}, {"role": "dev", "certSha256": None}])
        self.found = [(DEBUG, OTHER_KEY)]
        self.assertEqual(0, self.run_main([str(second), "--app-id", "ai.teemoon.dev", "--dev-builds", str(seen)])[0])

    def test_a_dev_pin_that_is_not_committed_lets_one_dev_key_build_through_and_no_second(self):
        """The record of the first build lives in one checkout; the pin must land in the change that makes the key. A pin
        filled in the working tree and never committed is not one: the second dev-key build is refused until it is."""
        pinned = [{"role": "app-signing", "certSha256": APP}, {"role": "dev", "certSha256": DEV, "publicKeySha256": DEV_KEY}]
        cs.PINS = _committed_pins_file([{"role": "app-signing", "certSha256": APP}, {"role": "dev", "certSha256": None}], working=pinned)
        d = pathlib.Path(tempfile.mkdtemp())
        first, second = d / "first.apk", d / "second.apk"
        first.write_bytes(b"first build"); second.write_bytes(b"second build")
        self.found = [(DEV, DEV_KEY)]
        # no --dev-cert: the build names no dev keystore, the working tree's pin is what knows the key
        rc, out = self.run_main([str(first), "--app-id", "ai.teemoon.dev"])
        self.assertEqual(0, rc, out)
        self.assertIn("not committed", out)
        rc, out = self.run_main([str(second), "--app-id", "ai.teemoon.dev"])
        self.assertEqual(1, rc, out)
        self.assertIn("commit it", out)
        self.assertFalse(cs.committed_pins(cs.PINS).dev_pinned)
        # committed: it passes
        _git(cs.PINS.parent, "commit", "-q", "-am", "pin the dev key")
        self.assertTrue(cs.committed_pins(cs.PINS).dev_pinned)
        rc, out = self.run_main([str(second), "--app-id", "ai.teemoon.dev"])
        self.assertEqual(0, rc, out)
        self.assertNotIn("WARNING", out)
        # a pins file outside any repository is never committed
        self.assertIsNone(cs.committed_pins(_pins_file(pinned)))

    def test_the_first_dev_key_build_s_record_is_shared_by_every_worktree(self):
        common = subprocess.run(["git", "rev-parse", "--path-format=absolute", "--git-common-dir"], cwd=TOOLS, capture_output=True, text=True)
        if common.returncode == 0:
            self.assertEqual(pathlib.Path(common.stdout.strip()), self._records())

    def test_a_record_that_does_not_read_lets_nothing_through(self):
        cs.PINS = _pins_file([{"role": "app-signing", "certSha256": APP}, {"role": "dev", "certSha256": None}])
        d = pathlib.Path(tempfile.mkdtemp())
        art = d / "x.apk"; art.write_bytes(b"a build")
        for name, flag, signer, extra in (("dev.json", "--dev-builds", (DEV, DEV_KEY), ["--dev-cert", DEV]),):
            rec = d / name; rec.write_text("{not json")
            self.found = [signer]
            rc, out = self.run_main([str(art), "--app-id", "ai.teemoon.dev", flag, str(rec)] + extra)
            self.assertEqual(1, rc, out)
            self.assertIn("does not read", out)

    def test_a_pinned_dev_key_is_refused_on_the_store_id(self):
        cs.PINS = _committed_pins_file([{"role": "app-signing", "certSha256": APP}, {"role": "dev", "certSha256": DEV, "publicKeySha256": DEV_KEY}])
        for signer in ((DEV, OTHER_KEY), ("ee" * 32, DEV_KEY)):
            self.found = [signer]
            rc, out = self.run_main([str(self.xab), "--app-id", "ai.teemoon"])
            self.assertEqual(1, rc, out)
            self.assertIn("is signed with the dev key", out)
            self.assertNotIn("WARNING", out)
        self.found = [(APP, APP_KEY)]
        self.assertEqual(0, self.run_main([str(self.xab), "--app-id", "ai.teemoon"])[0])

    def test_an_unknown_signer_on_the_dev_id_is_refused_once_the_dev_pin_is_set(self):
        """A security re-review, 2026-12-18: with the dev key pinned, the dev id is signed by the dev key and nothing else: any
        other key is refused, keystore or not."""
        cs.PINS = _committed_pins_file([{"role": "app-signing", "certSha256": APP, "publicKeySha256": APP_KEY},
                                        {"role": "dev", "certSha256": DEV, "publicKeySha256": DEV_KEY}])
        for found in ([(DEBUG, OTHER_KEY)], [("ee" * 32, "f1" * 32)], [(DEV, DEV_KEY), (DEBUG, OTHER_KEY)]):
            self.found = found
            rc, out = self.run_main([str(self.x), "--app-id", "ai.teemoon.dev"])
            self.assertEqual(1, rc, (found, out))
            self.assertIn("not the dev key", out)
        # the dev key passes; the pinned app-signing key does not
        self.found = [(DEV, DEV_KEY)]
        self.assertEqual(0, self.run_main([str(self.x), "--app-id", "ai.teemoon.dev"])[0])
        self.found = [(APP, APP_KEY)]
        self.assertEqual(1, self.run_main([str(self.x), "--app-id", "ai.teemoon.dev"])[0])
        # an unknown key on the dev id while the pin is still empty: the first-build rule's business, not this one
        cs.PINS = _pins_file([{"role": "app-signing", "certSha256": APP}, {"role": "dev", "certSha256": None}])
        self.found = [(DEBUG, OTHER_KEY)]
        self.assertEqual(0, self.run_main([str(self.xab), "--app-id", "ai.teemoon.dev"])[0])

    def test_with_the_dev_pin_set_a_build_named_dev_key_is_not_the_dev_key(self):
        """Round 7 of the re-review, 2026-12-18: the pin is D and the build names X with --dev-cert. On the dev id only the
        pinned role is the dev key: X is refused, D passes, and X on the store id is still refused (named keys stay stricter)."""
        X, X_KEY = "9a" * 32, "9b" * 32
        cs.PINS = _committed_pins_file([{"role": "app-signing", "certSha256": APP, "publicKeySha256": APP_KEY},
                                        {"role": "dev", "certSha256": DEV, "publicKeySha256": DEV_KEY}])
        named = ["--app-id", "ai.teemoon.dev", "--dev-cert", X, "--dev-pubkey", X_KEY]
        self.found = [(X, X_KEY)]
        rc, out = self.run_main([str(self.x)] + named)
        self.assertEqual(1, rc, out)
        self.assertIn("not the dev key", out)
        self.found = [(DEV, DEV_KEY)]
        self.assertEqual(0, self.run_main([str(self.x)] + named)[0])
        self.found = [(X, X_KEY)]
        rc, out = self.run_main([str(self.xab), "--app-id", "ai.teemoon", "--dev-cert", X, "--dev-pubkey", X_KEY])
        self.assertEqual(1, rc, out)
        self.assertIn("is signed with the dev key", out)

    def test_an_empty_dev_pin_is_skipped_with_a_warning(self):
        cs.PINS = _pins_file([{"role": "app-signing", "certSha256": APP}, {"role": "dev", "certSha256": None, "publicKeySha256": None}])
        self.found = [(DEV, DEV_KEY)]
        rc, out = self.run_main([str(self.xab), "--app-id", "ai.teemoon"])
        self.assertEqual(0, rc, out)
        self.assertIn("WARNING: the dev key is not pinned", out)

    def test_a_dev_pin_that_is_the_app_key_fails(self):
        cs.PINS = _pins_file([{"role": "app-signing", "certSha256": APP, "publicKeySha256": APP_KEY},
                              {"role": "dev", "certSha256": "ee" * 32, "publicKeySha256": APP_KEY}])
        self.found = [(DEV, DEV_KEY)]
        rc, out = self.run_main([str(self.x), "--app-id", "ai.teemoon.dev"])
        self.assertEqual(1, rc, out)
        self.assertIn("same key", out)

    def test_a_keystore_with_no_password_here_is_checked_by_its_committed_pin_and_says_so(self):
        """Headless builds (2026-12-19): the build names the app keystore but its password is in the OS keychain, so it
        passes --pin-checked app-signing instead of the keystore's digests. The committed pin does the keystore's work, and
        the run names the key it pin-checked."""
        cs.PINS = _committed_pins_file([{"role": "app-signing", "certSha256": APP, "publicKeySha256": APP_KEY},
                                        {"role": "upload", "certSha256": UPLOAD, "publicKeySha256": "b1" * 32},
                                        {"role": "dev", "certSha256": DEV, "publicKeySha256": DEV_KEY}])
        headless = ["--app-id", "ai.teemoon.dev", "--pin-checked", "app-signing", "--pin-checked", "upload",
                    "--dev-cert", DEV, "--dev-pubkey", DEV_KEY]
        self.found = [(DEV, DEV_KEY)]
        rc, out = self.run_main([str(self.x)] + headless)
        self.assertEqual(0, rc, out)
        self.assertIn(f"the app-signing keystore the build names was not read here", out)
        self.assertIn(f"checked by the committed app-signing pin (certSha256 {APP[:16]}…, publicKeySha256 {APP_KEY[:16]}…)", out)
        self.assertIn("checked by the committed upload pin", out)
        # the pin catches the app key on the dev id exactly as the keystore's digests would
        for signer in ((APP, OTHER_KEY), ("ee" * 32, APP_KEY), (UPLOAD, "b1" * 32)):
            self.found = [signer]
            rc, out = self.run_main([str(self.x)] + headless)
            self.assertEqual(1, rc, (signer, out))
            self.assertIn("is signed with the app key", out)
        # and the dev key pin-checked (a dev keystore with no password here) still keeps it off the store id
        self.found = [(DEV, DEV_KEY)]
        rc, out = self.run_main([str(self.xab), "--app-id", "ai.teemoon", "--pin-checked", "dev"])
        self.assertEqual(1, rc, out)
        self.assertIn("checked by the committed dev pin", out)
        self.assertIn("is signed with the dev key", out)

    def test_a_keystore_with_no_password_and_no_committed_pin_fails_never_skipped(self):
        # no pin for the role at all
        cs.PINS = _committed_pins_file([{"role": "app-signing", "certSha256": APP}, {"role": "upload", "certSha256": None},
                                        {"role": "dev", "certSha256": DEV, "publicKeySha256": DEV_KEY}])
        self.found = [(DEV, DEV_KEY)]
        rc, out = self.run_main([str(self.x), "--app-id", "ai.teemoon.dev", "--pin-checked", "upload"])
        self.assertEqual(1, rc, out)
        self.assertIn("the upload role has no committed pin", out)
        self.assertIn("not checked blind", out)
        # a pin only in the working tree is not a committed one
        cs.PINS = _committed_pins_file([{"role": "app-signing", "certSha256": APP}, {"role": "dev", "certSha256": None}],
                                       working=[{"role": "app-signing", "certSha256": APP},
                                                {"role": "dev", "certSha256": DEV, "publicKeySha256": DEV_KEY}])
        rc, out = self.run_main([str(self.x), "--app-id", "ai.teemoon.dev", "--pin-checked", "dev"])
        self.assertEqual(1, rc, out)
        self.assertIn("the dev role has no committed pin", out)
        # nor is a pins file outside any repository
        cs.PINS = _pins_file([{"role": "app-signing", "certSha256": APP, "publicKeySha256": APP_KEY}])
        self.found = [(DEBUG, OTHER_KEY)]
        rc, out = self.run_main([str(self.xab), "--app-id", "ai.teemoon", "--pin-checked", "app-signing"])
        self.assertEqual(1, rc, out)
        self.assertIn("no committed pin", out)
        # a role the pins do not know is a usage error
        import contextlib, io
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            cs.main([str(self.x), "--app-id", "ai.teemoon.dev", "--pin-checked", "staging"])


def _tool(name):
    if name == "apksigner":
        sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
        found = sorted(pathlib.Path(sdk, "build-tools").glob("*/apksigner")) if sdk else []
        return str(found[-1]) if found else None
    return shutil.which(name)


APKSIGNER, KEYTOOL, JARSIGNER = _tool("apksigner"), _tool("keytool"), _tool("jarsigner")


@unittest.skipUnless(APKSIGNER and KEYTOOL and JARSIGNER, "needs the SDK's apksigner and the JDK's keytool and jarsigner")
class Artifacts(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = pathlib.Path(tempfile.mkdtemp())
        cls.keys = {}
        for name in ("app", "dev"):
            ks = cls.dir / f"{name}.p12"
            subprocess.run([KEYTOOL, "-genkeypair", "-keystore", str(ks), "-storetype", "PKCS12", "-storepass", "test-only",
                            "-alias", name, "-keyalg", "EC", "-groupname", "secp256r1", "-dname", f"CN=test {name}", "-validity", "2"],
                           check=True, capture_output=True)
            cls.keys[name] = (ks, cs.keystore_digests(ks, "test-only", name, keytool=KEYTOOL))
        # the app's private key under a fresh self-signed certificate, kept as if it were the dev keystore
        fresh = cls.dir / "fresh.p12"
        shutil.copy(cls.keys["app"][0], fresh)
        subprocess.run([KEYTOOL, "-selfcert", "-keystore", str(fresh), "-storepass", "test-only", "-alias", "app",
                        "-dname", "CN=a fresh certificate", "-validity", "3"], check=True, capture_output=True)
        cls.keys["fresh"] = (fresh, cs.keystore_digests(fresh, "test-only", "app", keytool=KEYTOOL))
        # the tests' OWN pins, never the repository's (whose dev role now holds the real dev key): this run's throwaway app
        # and dev keys, committed in a scratch repository, read IN PLACE of tools/signing_pins.json (--pins-file)
        app, dev = cls.keys["app"][1], cls.keys["dev"][1]
        cls.base = _committed_pins_file([{"role": "app-signing", "certSha256": app[0], "publicKeySha256": app[1]},
                                         {"role": "upload", "certSha256": None},
                                         {"role": "dev", "certSha256": dev[0], "publicKeySha256": dev[1]}])
        # the same app key with the dev role still empty and uncommitted (the first dev-key build's rule)
        cls.pins = cls.dir / "pins.json"
        cls.pins.write_text(json.dumps({"keys": [{"role": "app-signing", "certSha256": app[0], "publicKeySha256": app[1]}]}))

        # in-process main(): the default records in a scratch directory, never the repository's
        cls._records = cs.records_dir
        cs.records_dir = lambda: cls.dir

    @classmethod
    def tearDownClass(cls):
        cs.records_dir = cls._records
        shutil.rmtree(cls.dir, ignore_errors=True)

    def unsigned(self, suffix):
        f = self.dir / f"u{len(list(self.dir.iterdir()))}{suffix}"
        with zipfile.ZipFile(f, "w") as z:
            z.writestr("AndroidManifest.xml", b"x")
            z.writestr("classes.dex", b"dex\n035\x00")
        return f

    def signed_apk(self, key):
        f = self.unsigned(".apk")
        ks, _ = self.keys[key]
        alias = "app" if key == "fresh" else key
        subprocess.run([APKSIGNER, "sign", "--ks", str(ks), "--ks-pass", "pass:test-only", "--min-sdk-version", "26",
                        "--ks-key-alias", alias, "--v1-signing-enabled", "false", str(f)], check=True, capture_output=True)
        return f

    def signed_aab(self, key):
        f = self.unsigned(".aab")
        ks, _ = self.keys[key]
        subprocess.run([JARSIGNER, "-keystore", str(ks), "-storepass", "test-only", str(f), "app" if key == "fresh" else key],
                       check=True, capture_output=True)
        return f

    def run_check(self, artifact, app_id, app="app", dev="dev", extra=()):
        """[app]: the release keystore the build read, or None (no release properties on this machine). [dev]: which
        keystore the build read as the dev key, or None (it pin-checks it, or names none). The pins are this class's own."""
        args = [sys.executable, "-I", str(TOOLS / "check_signing.py"), str(artifact), "--app-id", app_id, "--min-sdk", "26",
                "--pins-file", str(self.base)]
        if app:
            args += ["--app-cert", self.keys[app][1][0], "--app-pubkey", self.keys[app][1][1]]
        if dev:
            args += ["--dev-cert", self.keys[dev][1][0], "--dev-pubkey", self.keys[dev][1][1]]
        args += list(extra)
        # each run its own record of a first dev-key build, should one apply: never the repository's
        args += ["--dev-builds", str(pathlib.Path(tempfile.mkdtemp()) / "dev-key-builds.json")]
        env = dict(os.environ, APKSIGNER=APKSIGNER, KEYTOOL=KEYTOOL)
        return subprocess.run(args, capture_output=True, text=True, env=env)

    def test_the_fingerprint_of_a_keystore_is_its_signers(self):
        self.assertEqual([self.keys["app"][1]], cs.signers(self.signed_apk("app"), min_sdk=26, apksigner=APKSIGNER, keytool=KEYTOOL))
        self.assertEqual([self.keys["dev"][1]], cs.signers(self.signed_aab("dev"), min_sdk=26, apksigner=APKSIGNER, keytool=KEYTOOL))
        self.assertEqual([], cs.signers(self.unsigned(".apk"), min_sdk=26, apksigner=APKSIGNER, keytool=KEYTOOL))
        self.assertEqual([], cs.signers(self.unsigned(".aab"), min_sdk=26, apksigner=APKSIGNER, keytool=KEYTOOL))

    def test_the_app_key_on_a_dev_apk_and_bundle_fails_the_build(self):
        for artifact in (self.signed_apk("app"), self.signed_aab("app")):
            r = self.run_check(artifact, "ai.teemoon.dev")
            self.assertEqual(1, r.returncode, r.stdout + r.stderr)
            self.assertIn("app key", r.stdout)

    def test_the_dev_key_on_a_store_apk_and_bundle_fails_the_build(self):
        for artifact in (self.signed_apk("dev"), self.signed_aab("dev")):
            r = self.run_check(artifact, "ai.teemoon")
            self.assertEqual(1, r.returncode, r.stdout + r.stderr)
            self.assertIn("dev key", r.stdout)

    def test_the_right_keys_pass(self):
        for artifact, app_id in ((self.signed_apk("dev"), "ai.teemoon.dev"), (self.signed_aab("app"), "ai.teemoon"),
                                 (self.signed_apk("app"), "ai.teemoon"), (self.unsigned(".apk"), "ai.teemoon.dev")):
            r = self.run_check(artifact, app_id)
            self.assertEqual(0, r.returncode, (artifact.name, app_id, r.stdout + r.stderr))

    def test_the_tests_pins_are_their_own(self):
        # the repository's dev role is the real dev key; this class reads only its throwaway one
        real = cs.load_pins().dev
        self.assertFalse(real.holds(*self.keys["dev"][1]))
        self.assertTrue(cs.committed_pins(self.base).dev.holds(*self.keys["dev"][1]))

    def test_the_app_key_on_a_dev_apk_has_no_flag_left(self):
        r = self.run_check(self.signed_apk("app"), "ai.teemoon.dev", extra=["--dev-key-move"])
        self.assertEqual(2, r.returncode, r.stdout + r.stderr)
        self.assertIn("unrecognized arguments: --dev-key-move", r.stderr)

    def test_a_readable_keystore_is_still_checked_by_its_keystore(self):
        # the build read an app keystore whose key the pins do not hold: its digests, not the pins, catch it on the dev id
        other = self.dir / "other.p12"
        subprocess.run([KEYTOOL, "-genkeypair", "-keystore", str(other), "-storetype", "PKCS12", "-storepass", "test-only",
                        "-alias", "other", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=test other", "-validity", "2"],
                       check=True, capture_output=True)
        self.keys["other"] = (other, cs.keystore_digests(other, "test-only", "other", keytool=KEYTOOL))
        try:
            apk = self.unsigned(".apk")
            subprocess.run([APKSIGNER, "sign", "--ks", str(other), "--ks-pass", "pass:test-only", "--min-sdk-version", "26",
                            "--ks-key-alias", "other", "--v1-signing-enabled", "false", str(apk)], check=True, capture_output=True)
            r = self.run_check(apk, "ai.teemoon.dev", app="other")
            self.assertEqual(1, r.returncode, r.stdout + r.stderr)
            self.assertIn("is signed with the app key", r.stdout)
            self.assertNotIn("not read here", r.stdout)
        finally:
            del self.keys["other"]

    def test_a_headless_build_pin_checks_the_keystore_it_cannot_open(self):
        # the app keystore unread (its password is in the OS keychain), the dev keystore read: the dev build passes and
        # says which key was pin-checked; an app-key dev build is refused by the pin alone
        r = self.run_check(self.signed_apk("dev"), "ai.teemoon.dev", app=None, extra=["--pin-checked", "app-signing"])
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn("checked by the committed app-signing pin", r.stdout)
        for artifact in (self.signed_apk("app"), self.signed_aab("app"), self.signed_apk("fresh")):
            r = self.run_check(artifact, "ai.teemoon.dev", app=None, extra=["--pin-checked", "app-signing"])
            self.assertEqual(1, r.returncode, (artifact.name, r.stdout + r.stderr))
            self.assertIn("is signed with the app key", r.stdout)
        # a role with no committed pin is not let through on a keystore nobody read
        r = self.run_check(self.signed_apk("dev"), "ai.teemoon.dev", app=None, extra=["--pin-checked", "upload"])
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("not checked blind", r.stdout)

    def test_the_app_keystore_as_dev_key_with_no_release_properties_fails(self):
        # no --app-cert at all (no ~/.teemoon-release on this machine), the app keystore named as the dev keystore:
        # the pins still know the app key, as the dev key and as the dev app's signer
        for artifact in (self.signed_apk("app"), self.signed_aab("app")):
            r = self.run_check(artifact, "ai.teemoon.dev", app=None, dev="app")
            self.assertEqual(1, r.returncode, r.stdout + r.stderr)
            self.assertIn("same key", r.stdout)
            self.assertIn("is signed with the app key", r.stdout)

    def test_the_app_key_under_a_fresh_self_signed_certificate_fails(self):
        self.assertNotEqual(self.keys["app"][1][0], self.keys["fresh"][1][0], "another certificate")
        self.assertEqual(self.keys["app"][1][1], self.keys["fresh"][1][1], "the same public key")
        for artifact in (self.signed_apk("fresh"), self.signed_aab("fresh")):
            for app in ("app", None):   # release properties present, or only the pins
                r = self.run_check(artifact, "ai.teemoon.dev", app=app, dev="fresh")
                self.assertEqual(1, r.returncode, (artifact.name, app, r.stdout + r.stderr))
                self.assertIn("same key", r.stdout)
                self.assertIn("is signed with the app key", r.stdout)

    def test_main_with_no_flags_reads_the_module_pins(self):
        # what tools/pixel_install.py runs: no --pins, no --app-cert. The module's PINS, read at call time, is all it has.
        saved = cs.PINS
        cs.PINS = self.pins
        os.environ["APKSIGNER"], os.environ["KEYTOOL"] = APKSIGNER, KEYTOOL
        try:
            for artifact in (self.signed_apk("app"), self.signed_aab("app"), self.signed_apk("fresh")):
                self.assertEqual(1, cs.main([str(artifact), "--app-id", "ai.teemoon.dev"]), artifact.name)
            self.assertEqual(0, cs.main([str(self.signed_apk("dev")), "--app-id", "ai.teemoon.dev"]))
            # the build's own dev-key builds while the dev pin is empty: the first passes and prints its pin, the second is refused
            seen = str(pathlib.Path(tempfile.mkdtemp()) / "dev-key-builds.json")
            dev = ["--app-id", "ai.teemoon.dev", "--dev-cert", self.keys["dev"][1][0], "--dev-builds", seen]
            self.assertEqual(0, cs.main([str(self.signed_apk("dev"))] + dev))
            self.assertEqual(1, cs.main([str(self.signed_apk("dev"))] + dev))
        finally:
            cs.PINS = saved

    def test_describe_prints_what_a_pin_needs(self):
        r = subprocess.run([sys.executable, "-I", str(TOOLS / "check_signing.py"), "--describe", str(self.signed_aab("app"))],
                           capture_output=True, text=True, env=dict(os.environ, KEYTOOL=KEYTOOL))
        self.assertIn("publicKeySha256 " + self.keys["app"][1][1], r.stdout)

    def test_a_signature_that_does_not_verify_fails_loud(self):
        f = self.signed_apk("dev")
        data = bytearray(f.read_bytes())
        at = data.find(b"dex\n035")
        data[at + 4] ^= 0x01   # a stored entry's byte: the v2 digest no longer matches
        f.write_bytes(bytes(data))
        r = self.run_check(f, "ai.teemoon.dev")
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("does not verify", r.stdout)


if __name__ == "__main__":
    unittest.main()
