#!/usr/bin/env python3
"""Offline checks for check_release_devtools.py: no Gradle. Fixtures are built here.

    python3 -I tools/test_check_release_devtools.py     (or: python3 -I -m pytest tools/test_check_release_devtools.py)

A clean APK and AAB pass; the package in a dex, a word of the page's copy, the file marker in a dex or in resources
(UTF-8 and UTF-16), and an artifact with no dex each fail. The copy list is read from the real source.
"""
import pathlib, sys, tempfile, unittest, zipfile

TOOLS = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
import check_release_devtools as crd  # noqa: E402

WORDS, MARKS, LISTS = crd.source_marks()
# the public source tree has no dev sources: what is read from them is checked where they are
needs_dev_sources = unittest.skipUnless(crd.DEV_TOOLS.is_dir(), "no app/src/devTools in this tree")


def dex(*strings):
    return b"dex\n035\x00" + b"".join(crd.dex_string(s) for s in strings)


def artifact(entries, suffix=".apk"):
    f = tempfile.NamedTemporaryFile(suffix=suffix, delete=False)
    with zipfile.ZipFile(f, "w") as z:
        for name, data in entries.items():
            z.writestr(name, data)
    return f.name


CLEAN = dex("Lai/teemoon/app/DevPages;", "Lai/teemoon/app/DevPage;", "developer mode", "backup_rules", "allowBackup")


class CheckReleaseDevTools(unittest.TestCase):
    @needs_dev_sources
    def test_the_source_gives_the_copy_and_the_markers(self):
        self.assertIn("back up (dev)", WORDS)
        self.assertIn("restore (dev)", WORDS)
        self.assertGreaterEqual(len(WORDS), 15)
        self.assertEqual(["TMDEVBAK", "tmdevbak"], MARKS)
        # a folded concatenation is one string, as the compiler makes it
        self.assertTrue(any(w.startswith("chats with their images, saved places") and w.endswith("cannot be opened.") for w in WORDS))

    def test_a_clean_apk_and_aab_pass(self):
        self.assertEqual([], crd.check(artifact({"classes.dex": CLEAN, "AndroidManifest.xml": b"\x03\x00", "resources.arsc": b"backup_rules"})))
        self.assertEqual([], crd.check(artifact({"base/dex/classes.dex": CLEAN, "base/manifest/AndroidManifest.xml": b"x"}, ".aab")))

    def test_the_package_in_any_dex_fails(self):
        for name in ("classes.dex", "classes3.dex"):
            got = crd.check(artifact({"classes.dex": CLEAN, name: dex("Lai/teemoon/app/devbackup/DevBackupWriter;")}))
            self.assertTrue(any(f.startswith("(a)") for f in got), got)
        got = crd.check(artifact({"base/dex/classes.dex": CLEAN, "feature/dex/classes2.dex": dex("Lai/teemoon/app/devbackup/DevBackupReader;")}, ".aab"))
        self.assertTrue(any("feature/dex/classes2.dex" in f for f in got), got)

    @needs_dev_sources
    def test_each_word_of_the_page_fails_as_a_whole_string_only(self):
        for w in WORDS:
            got = crd.check(artifact({"classes.dex": CLEAN + crd.dex_string(w)}))
            self.assertTrue(any(f.startswith("(b)") for f in got), w)
        # inside a longer string it is another string
        self.assertEqual([], crd.check(artifact({"classes.dex": dex(WORDS[0] + ", they said")})))

    @needs_dev_sources
    def test_the_file_marker_fails_anywhere(self):
        for entry, data in (("classes.dex", dex("TMDEVBAK")), ("resources.arsc", "tmdevbak".encode("utf-16-le")),
                            ("assets/x.bin", b"....TMDEVBAK....")):
            got = crd.check(artifact({"classes.dex": CLEAN, entry: CLEAN + data if entry == "classes.dex" else data}))
            self.assertTrue(any(f.startswith("(c)") for f in got), entry)

    def test_a_manifest_or_resource_naming_it_fails(self):
        got = crd.check(artifact({"classes.dex": CLEAN, "AndroidManifest.xml": ".devbackup.DevBackupActivity".encode("utf-16-le")}))
        self.assertTrue(any("AndroidManifest.xml" in f for f in got), got)
        got = crd.check(artifact({"classes.dex": CLEAN, "res/xml/dev_paths.xml": b'<files-path name="DevBackup" path="."/>'}))
        self.assertTrue(any("res/xml/dev_paths.xml" in f for f in got), got)

    @needs_dev_sources
    def test_the_passphrase_word_list_fails_anywhere(self):
        # the EFF list the dev build draws the backup's six words from (DevBackupWords.kt): dev builds only
        self.assertEqual(["abacus abdomen abdominal"], crd.wordlist_marks())
        got = crd.check(artifact({"classes.dex": CLEAN + crd.dex_string("abacus abdomen abdominal abide abiding")}))
        self.assertTrue(any(f.startswith("(d)") for f in got), got)

    def test_the_dev_apps_icon_fails_by_its_name_or_in_the_resource_table(self):
        icons = sorted(p.stem for p in (TOOLS.parent / "app/src/devIcon/res/drawable").glob("*.xml"))
        if (TOOLS.parent / "app/src/devIcon").is_dir():
            self.assertGreaterEqual(len(icons), 2)
            self.assertTrue(all(i.startswith(crd.ICON_MARK) for i in icons), icons)
        else:
            icons = [crd.ICON_MARK + "_ribbon"]
        for table, data in (("resources.arsc", icons[0].encode()), ("resources.arsc", icons[0].encode("utf-16-le")), ("base/resources.pb", icons[0].encode()), (f"res/drawable/{icons[0]}.xml", b"x")):
            got = crd.check(artifact({"classes.dex": CLEAN, table: data}))
            self.assertTrue(any(f.startswith("(e)") for f in got), table)
        self.assertEqual([], crd.check(artifact({"classes.dex": CLEAN, "resources.arsc": b"ic_launcher ic_launcher_foreground ic_launcher_monochrome"})))

    def test_an_aab_manifest_naming_it_fails(self):
        got = crd.check(artifact({"base/dex/classes.dex": CLEAN, "base/manifest/AndroidManifest.xml": b"\x0a\x1fai.teemoon.app.devbackup.Restore"}, ".aab"))
        self.assertTrue(any("base/manifest/AndroidManifest.xml" in f for f in got), got)

    def test_no_dex_is_not_a_pass(self):
        got = crd.check(artifact({"AndroidManifest.xml": b"x"}))
        self.assertTrue(any("no dex" in f for f in got), got)


if __name__ == "__main__":
    unittest.main()
