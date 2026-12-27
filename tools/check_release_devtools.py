#!/usr/bin/env python3
"""No store build carries the dev backup or the dev app's icon, read from its bytes (the maintainer's call, 2026-12-17).

    python3 -I tools/check_release_devtools.py app/build/outputs/apk/release/app-release.apk
    python3 -I tools/check_release_devtools.py app/build/outputs/bundle/release/app-release.aab

The dev build (debug, and a release made with `-Pteemoon.devId=true`) has a backup and restore of chats, keys and
settings: app/src/devTools, package ai.teemoon.app.devbackup. The store build's promise is "no conversation export", so
every other variant compiles app/src/devToolsOff's empty list instead (app/build.gradle.kts), and this reads the packaged
artifact to prove it. It FAILS when any of these holds, in ANY entry of the APK / AAB (every dex of every module, the
manifests, resources.arsc / resources.pb, res/, assets/):

  (a) the package is there: the bytes "ai/teemoon/app/devbackup" or "ai.teemoon.app.devbackup", or "devbackup" /
      "DevBackup" in any letter case, as UTF-8 or UTF-16 (a class, a resource name, a manifest entry);
  (b) one of the page's words is a string in a dex: every `const val` of DevBackupCopy (read from the source, so a new
      line of copy is covered the day it lands), matched as a whole dex string_data item;
  (c) the file format's markers are anywhere: DevBackupFormat.MAGIC and EXTENSION, as UTF-8 or UTF-16;
  (e) the dev app's icon is there (app/src/devIcon): the bytes "ic_launcher_dev" in any entry's name or content, as UTF-8 or UTF-16;
  (d) the passphrase word list is anywhere: the first three words of DevBackupWords.kt's EFF list, as the dex holds them.

In a source tree without app/src/devTools there is nothing to read (b), (c) and (d) from; (a) and (e) are checked.
Exit 0 and "ok ..." on a clean artifact; exit 1 and every finding otherwise. An artifact with no dex is a failure, not a
pass. Standard library only (DEXDUMP, which the Gradle hook sets for check_release_seeds.py, is not used here).
"""

import pathlib
import re
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
DEV_TOOLS = ROOT / "app/src/devTools"
SOURCES = DEV_TOOLS / "kotlin/ai/teemoon/app/devbackup"
PACKAGE_MARKS = ["devbackup"]            # (a), case-folded: also covers DevBackup*, ai/teemoon/app/devbackup, dev-backup is (b)'s
FORMAT_CONSTS = ("MAGIC", "EXTENSION")   # (c), from DevBackupCrypto.kt
ICON_MARK = "ic_launcher_dev"             # (e), every drawable of src/devIcon starts so
WORDLIST = "DevBackupWords.kt"           # (d)
DEX = re.compile(r"(?:[^/]+/dex/)?classes\d*\.dex")

_CONST = re.compile(r'const val (\w+)\s*=\s*((?:"(?:[^"\\]|\\.)*"\s*\+?\s*)+)')
_LITERAL = re.compile(r'"((?:[^"\\]|\\.)*)"')


def string_consts(path):
    """{name: value} of a Kotlin file's `const val NAME = "a" + "b"` strings (concatenations folded, as the compiler folds them)."""
    out = {}
    for name, body in _CONST.findall(pathlib.Path(path).read_text()):
        out[name] = "".join(bytes(p, "utf-8").decode("unicode_escape").encode("latin-1").decode("utf-8") if "\\" in p else p
                            for p in _LITERAL.findall(body))
    return out


def copy_strings(sources=SOURCES):
    """The page's words: DevBackupCopy's constants. Fewer than 15 means the source moved or the parse broke."""
    text = (sources / "DevBackupModel.kt").read_text()
    start = text.index("object DevBackupCopy")
    block = text[start:text.index("\n}\n", start)]
    words = sorted(set(v for v in (
        "".join(_LITERAL.findall(body)) for _, body in _CONST.findall(block)) if v))
    if len(words) < 15:
        sys.exit(f"FAIL: found {len(words)} DevBackupCopy strings under {sources}; expected the page's full copy")
    return words


def format_marks(sources=SOURCES):
    consts = string_consts(sources / "DevBackupCrypto.kt")
    marks = [consts[n] for n in FORMAT_CONSTS if consts.get(n)]
    if len(marks) != len(FORMAT_CONSTS):
        sys.exit(f"FAIL: DevBackupFormat's {FORMAT_CONSTS} were not found under {sources}")
    return marks


def wordlist_marks(sources=SOURCES):
    """The EFF list's first three words, read from the source: its first constant starts with them."""
    m = re.search(r'const val W0 = "((?:\S+ ){2}\S+) ', (sources / WORDLIST).read_text())
    if not m:
        sys.exit(f"FAIL: the word list's first constant was not found in {sources / WORDLIST}")
    return [m.group(1)]


def dex_string(s):
    """A dex string_data item as it sits in the pool: uleb128 length (UTF-16 units), MUTF-8 bytes, NUL."""
    b, n, out = s.encode(), len(s), bytearray()
    while True:
        out.append((n & 0x7F) | (0x80 if n > 0x7F else 0))
        n >>= 7
        if not n:
            return bytes(out) + b + b"\x00"


def _has(data_lower, mark):
    m = mark.lower()
    return m.encode() in data_lower or m.encode("utf-16-le") in data_lower


def source_marks():
    """(words, markers, word list) read from the dev sources. All empty in a tree with no src/devTools at all (the public
    one): (a) and (e) still hold there. With src/devTools present, a source that moved fails."""
    if not DEV_TOOLS.is_dir():
        return [], [], []
    return copy_strings(), format_marks(), wordlist_marks()


def check(path, words=None, marks=None, lists=None):
    if words is None or marks is None or lists is None:
        read = source_marks()
        words, marks, lists = (given if given is not None else r for given, r in zip((words, marks, lists), read))
    findings, dexes = [], 0
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            data = z.read(name)
            lower = data.lower()
            for m in PACKAGE_MARKS:
                if _has(lower, m):
                    findings.append(f'(a) "{m}" in {name}')
            if _has(lower, ICON_MARK) or ICON_MARK in name:
                findings.append(f'(e) the dev app\'s icon in {name}')
            for m in marks:
                if _has(lower, m):
                    findings.append(f'(c) the backup file marker "{m}" in {name}')
            for m in lists:
                if _has(lower, m):
                    findings.append(f'(d) the passphrase word list ("{m}") in {name}')
            if DEX.fullmatch(name):
                dexes += 1
                for w in words:
                    if dex_string(w) in data:
                        findings.append(f'(b) the dev backup page\'s "{w[:40]}" in {name}')
    if not dexes:
        findings.append("(b) no dex file found: nothing was scanned")
    return findings


def main():
    if len(sys.argv) != 2 or not sys.argv[1].endswith((".apk", ".aab")):
        sys.exit(__doc__)
    path = sys.argv[1]
    words, marks, lists = source_marks()
    findings = check(path, words, marks, lists)
    if findings:
        print(f"FAIL {path}: {len(findings)} findings")
        for f in findings:
            print("  " + f)
        sys.exit(1)
    if not words:
        print(f"ok {path}: no dev backup package, no dev icon (this tree has no dev sources to read more marks from)")
        return
    print(f"ok {path}: no dev backup package, none of its {len(words)} strings, no backup file marker, no passphrase word list, no dev icon")


if __name__ == "__main__":
    main()
