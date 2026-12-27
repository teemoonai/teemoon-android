#!/usr/bin/env python3
"""The store build cannot be seeded, read from its bytes (pm 2026-12-06, after line/112 added seed_near_key_check: a seeded
launch answers near.ai's attestation key check on key-add, so the seeding hooks are a trust surface, not only test tooling).

    python3 -I tools/check_release_seeds.py app/build/outputs/apk/release/app-release.apk
    python3 -I tools/check_release_seeds.py app/build/outputs/bundle/release/app-release.aab
    python3 -I tools/check_release_seeds.py --dev-app <the ai.teemoon.dev release build>   # skips (f) only

Every UI-test seed (the `uitesting` launch extras: preset places, keys from host files, a fake Brave host, a wiped store, a
pinned attestation outcome, near.ai's key check answered locally, ...) enters through UiTestSeeding.consumeArm, which
answers false unless the build is debuggable (FLAG_DEBUGGABLE) or a measured build type (BENCHMARK_SEEDING). Until
2026-12-06 that was one runtime branch in a class every release shipped (the first run of this check on line/112's release
APK: 35 keys, the class and 8 entry points). Since then UiTestSeeding and MainActivity's seeding blocks (LaunchSeeding) are
in app/src/seeding, compiled only into debug and the measured build types; release compiles the no-op LaunchSeeding of
app/src/seedingOff (app/build.gradle.kts). iOS compiles its DEBUG hooks out and checks the strings are absent
(check_release_no_designtour); this is the same check for Android, plus the runtime gate should the class ship again.
It FAILS when any of these holds:

  (a) the manifest says android:debuggable="true" (APK binary XML, or the AAB's proto manifest): consumeArm's gate is
      open, and so is `run-as`, which writes the arm marker;
  (b) a seeding extra's key is a string in the dex: every `const val EXTRA_*` of UiTestSeeding.kt (read from the source,
      so a new extra is covered the day it lands), its marker file and key directory names, and MainActivity's own
      "seed_route" and "scroll_trace";
  (c) the seeding code itself is in the dex: the UiTestSeeding classes, the scripted-reply fixture (ScriptedReplyTransport,
      StreamingReplyFixture), the stand-in for every key check and its model lists (UiTestKeyWire, UiTestModelsFixture), or a
      seeding entry point by name (consumeArm, seedLongThread, ...);
  (d) the class still ships but consumeArm no longer reads ApplicationInfo.flags and masks FLAG_DEBUGGABLE (0x2): the one
      line that keeps a store launch from being seeded. Read from dexdump's disassembly (Android SDK build-tools;
      $ANDROID_HOME). Checked only while the class ships; once (c) passes there is nothing left to gate;
  (e) a trust override the 1.2.0 audit removed from the session is back by name (2026-12-08): ConfidentialSession's
      public uiTestSeed / uiTestSeededDegraded / uiTestPlantsPendingVerifier / uiTestServices vars, their accessors, or
      the ConfidentialSession$UiTestSeed class. With R8 off they and their readers shipped in every release dex after
      11788f45 took the writers out, so one release writer could have forced the verdict. The seed now enters only
      through TrustSeedSource, whose mutable implementation (UiTestTrustSeeds) is src/seeding's and is caught by (c).
      Also nearScopeOverride's setter made PUBLIC (setNearScopeOverride): the send-gate kit vectors' read scope stays an
      internal var, whose setter compiles to setNearScopeOverride$confidential and is reachable from :confidential only
      (its move into TrustSeedSource would rewrite seven suites' sessions; open for 1.2.1, NoTestDoubleInMainTest's tripwire
      keeps main code from assigning it). A public setter would let any release writer in app hand the gate a scope.
  (f) the dev app's build time is in the dex (BuildConfig.DEV_BUILD_TIME, backlog #138, 2026-12-18): it exists only in the
      dev app's variants (`-Pteemoon.devId=true`, ai.teemoon.dev). In the store build it would make two builds of one tag
      differ, which release-verify.yml's byte-for-byte rebuild refuses, and the store's version line would carry a date.
      `--dev-app` (the gradle check on a devId build) skips this one finding and nothing else.
  (g) VerifierTiming's offline fixtures are packaged (assets/verifier-timing/: upstream's SNP report and CRL, TDX quote and
      collateral, #137, 2026-12-19; security review of the split, 2026-12-19). app/build.gradle.kts adds them to the seeding
      variants' assets only; the timing class itself is caught by (c). An APK's assets/ and every bundle module's assets/ are read.

Strings are matched as whole dex string_data items (length byte, bytes, NUL), as check_release_themes.py (deleted with the hidden themes, 2026-12-09) matched its
names, so "seed_presets" never matches inside a longer string. Exit 0 and "ok ..." on a clean build; exit 1 and every
finding otherwise. Standard library and dexdump only.
"""

import glob
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
# wherever the seeding source lives (app/src/seeding since 2026-12-06; src/main before)
SEEDING_SOURCES = "app/src/*/kotlin/ai/teemoon/app/UiTestSeeding.kt"
OTHER_KEYS = ["seed_route", "scroll_trace"]   # MainActivity reads these two by literal
# the prefix catches UiTestSeeding$Plan and UiTestSeedingKt; the scripted reply (src/seeding since 2026-12-06, reached from
# AppState only through LaunchSeeding.scriptedTransport) and its companion
SEED_CLASSES = ["Lai/teemoon/app/UiTestSeeding", "Lai/teemoon/app/ScriptedReplyTransport",
                "Lai/teemoon/app/StreamingReplyFixture", "Lai/teemoon/app/UiTestTrustSeeds", "Lai/teemoon/app/TrustReplaySeeding",
                "Lai/teemoon/app/VerifierTiming",
                # what answers a seeded launch's key checks in place of the provider, near.ai's included, and the lists it serves
                # (2026-12-23: neither was named, and UiTestKeyWire needs nothing of UiTestSeeding's to compile)
                "Lai/teemoon/app/UiTestKeyWire", "Lai/teemoon/app/UiTestModelsFixture"]
ENTRY_POINTS = ["consumeArm", "seedLongThread", "seedFixtureThreads", "seedManyThreads", "seedIncidentThreads",
                "seedIncidentIndex", "seedAuditsIndex", "plantConfig", "instrumentationArmed"]
# (e) the session's removed trust-override doors (audit 2026-12-08): field names, Kotlin accessors, the seed class
REMOVED_OVERRIDES = [f"{pre}{n}" for n in ("UiTestSeed", "UiTestSeededDegraded", "UiTestPlantsPendingVerifier", "UiTestServices")
                     for pre in ("get", "set")] + ["uiTestSeed", "uiTestSeededDegraded", "uiTestPlantsPendingVerifier",
                                                    "uiTestServices", "isUiTestSeededDegraded", "isUiTestPlantsPendingVerifier",
                                                    "Lai/teemoon/confidential/ConfidentialSession$UiTestSeed;",
                                                    # nearScopeOverride's setter made public (internal compiles to ...$confidential)
                                                    "setNearScopeOverride"]
ARM_AT = ("Lai/teemoon/app/UiTestSeeding;", "consumeArm")
# (f) the dev app's build-time field (app/build.gradle.kts, DEV_BUILD_TIME): never in a store build
DEV_ONLY_FIELDS = ["DEV_BUILD_TIME"]
DEBUGGABLE_ATTR = 0x0101000F


def seed_keys(root=ROOT):
    """The launch-extra keys and marker names UiTestSeeding declares, from its Kotlin source."""
    keys = set(OTHER_KEYS)
    files = glob.glob(str(root / SEEDING_SOURCES))
    for f in files:
        for name, value in re.findall(r'const val (\w+)\s*=\s*"([^"]+)"', pathlib.Path(f).read_text()):
            if name.startswith("EXTRA_") or name in ("ARM_FILE", "KEY_DIR"):
                keys.add(value)
    if len(keys) < 20:   # the source moved, or the parse broke: an empty list would pass every APK
        sys.exit(f"FAIL: found {len(keys)} seeding keys under {SEEDING_SOURCES}; expected the full EXTRA_* set")
    return sorted(keys)


def dex_string(s):
    """A dex string_data item as it sits in the pool: uleb128 length (UTF-16 units; ASCII here), bytes, NUL."""
    b, n, out = s.encode(), len(s), bytearray()
    while True:
        out.append((n & 0x7F) | (0x80 if n > 0x7F else 0))
        n >>= 7
        if not n:
            return bytes(out) + b + b"\x00"


# --- (a) the manifest ------------------------------------------------------------------------------------------------

def axml_debuggable(data):
    """True/False from a binary AndroidManifest.xml (APK): any attribute android:debuggable set to a true boolean."""
    import struct
    strings, resmap, pos = [], [], 8
    while pos + 8 <= len(data):
        ctype, hsize, csize = struct.unpack_from("<HHI", data, pos)
        if csize < 8:
            break
        if ctype == 0x0001:   # string pool
            count, _, flags, start = struct.unpack_from("<IIII", data, pos + 8)
            utf8 = flags & 0x100
            for i in range(count):
                o = pos + start + struct.unpack_from("<I", data, pos + hsize + 4 * i)[0]
                if utf8:
                    o += 2 if data[o] & 0x80 else 1            # UTF-16 length
                    n = data[o]; o += 1
                    if n & 0x80:
                        n = ((n & 0x7F) << 8) | data[o]; o += 1
                    strings.append(data[o:o + n].decode("utf-8", "replace"))
                else:
                    n = struct.unpack_from("<H", data, o)[0]; o += 2
                    strings.append(data[o:o + 2 * n].decode("utf-16-le", "replace"))
        elif ctype == 0x0180:   # resource ids of the attribute names
            resmap = list(struct.unpack_from(f"<{(csize - hsize) // 4}I", data, pos + hsize))
        elif ctype == 0x0102:   # start element
            astart, asize, acount = struct.unpack_from("<HHH", data, pos + hsize + 8)
            for i in range(acount):
                a = pos + hsize + astart + i * asize
                name, dtype, value = struct.unpack_from("<I", data, a + 4)[0], data[a + 15], struct.unpack_from("<I", data, a + 16)[0]
                rid = resmap[name] if name < len(resmap) else 0
                if rid == DEBUGGABLE_ATTR or (name < len(strings) and strings[name] == "debuggable"):
                    if dtype != 0x12 or value != 0:   # not a false boolean: a true one, or a reference we cannot read
                        return True
        pos += csize
    return False


def _proto_fields(data):
    """(field number, wire type, value) of one protobuf message; length-delimited values as bytes."""
    pos = 0
    while pos < len(data):
        key, pos = _varint(data, pos)
        field, wire = key >> 3, key & 7
        if wire == 0:
            v, pos = _varint(data, pos)
        elif wire == 2:
            n, pos = _varint(data, pos)
            v, pos = data[pos:pos + n], pos + n
        elif wire == 5:
            v, pos = data[pos:pos + 4], pos + 4
        elif wire == 1:
            v, pos = data[pos:pos + 8], pos + 8
        else:
            raise ValueError("unsupported wire type")
        yield field, wire, v


def _varint(data, pos):
    shift = result = 0
    while True:
        b = data[pos]; pos += 1
        result |= (b & 0x7F) << shift; shift += 7
        if not b & 0x80:
            return result, pos


def proto_debuggable(node):
    """True/False from the AAB's proto manifest (aapt2 Resources.proto: XmlNode > XmlElement > XmlAttribute)."""
    for f, w, element in _proto_fields(node):
        if f != 1 or w != 2:
            continue
        for g, wg, v in _proto_fields(element):
            if g == 4 and wg == 2:   # XmlAttribute: name 2, value 3, resource_id 5, compiled_item 6 (Item.prim 7: boolean 8)
                attr = {h: x for h, _, x in _proto_fields(v)}
                if attr.get(5) == DEBUGGABLE_ATTR or attr.get(2) == b"debuggable":
                    prim = {h: x for h, _, x in _proto_fields(attr.get(6, b""))}.get(7)
                    false = attr.get(3) == b"false" or (prim is not None and {h: x for h, _, x in _proto_fields(prim)}.get(8) == 0)
                    if not false:
                        return True
            elif g == 5 and wg == 2 and proto_debuggable(v):   # child XmlNode
                return True
    return False


# --- (b)–(d) the dex -------------------------------------------------------------------------------------------------

def dexdump():
    pinned = os.environ.get("DEXDUMP")   # the Gradle hook (CheckReleaseSeeds) names the build's own build-tools
    if pinned:
        if not os.access(pinned, os.X_OK):
            sys.exit(f"FAIL: DEXDUMP={pinned} is not an executable dexdump")
        return pinned
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
    found = sorted(glob.glob(os.path.join(home, "build-tools", "*", "dexdump")))
    if not found:
        sys.exit("FAIL: no dexdump under $ANDROID_HOME/build-tools: cannot read the dex code (set ANDROID_HOME)")
    return found[-1]


def disassemble(dex_bytes):
    """{(class, method): [instruction lines]} from dexdump -d."""
    with tempfile.NamedTemporaryFile(suffix=".dex", delete=False) as f:
        f.write(dex_bytes)
        path = f.name
    try:
        out = subprocess.run([dexdump(), "-d", path], capture_output=True, text=True, errors="replace", check=True).stdout
    finally:
        os.unlink(path)
    return parse_disassembly(out)


def parse_disassembly(text):
    code, cls, meth = {}, None, None
    for line in text.splitlines():
        m = re.match(r"\s*Class descriptor\s*:\s*'(.*)'", line)
        if m:
            cls, meth = m.group(1), None; continue
        m = re.match(r"\s*name\s*:\s*'(.*)'", line)
        if m:
            meth = m.group(1); code.setdefault((cls, meth), []); continue
        if meth and re.match(r"[0-9a-f]{6}:", line):
            code[(cls, meth)].append(line)
    return code


def arm_gate_ok(lines):
    """consumeArm reads ApplicationInfo.flags and masks FLAG_DEBUGGABLE (0x2), as `flags and FLAG_DEBUGGABLE` compiles."""
    reads = any(re.search(r"\biget v\d+, v\d+, Landroid/content/pm/ApplicationInfo;\.flags:I", l) for l in lines)
    masks = any(re.search(r"\band-int/lit(?:8|16) v\d+, v\d+, #int 2\b", l) for l in lines)
    return reads and masks


def check_dex(name, data, keys, disasm=disassemble, dev_app=False):
    findings = []
    for f in [] if dev_app else DEV_ONLY_FIELDS:
        if dex_string(f) in data:
            findings.append(f"(f) the dev app's build time {f} in {name}: a store build carries no build-time field")
    for k in keys:
        if dex_string(k) in data:
            findings.append(f'(b) seeding key "{k}" in {name}')
    for c in SEED_CLASSES:
        if c.encode() in data:
            findings.append(f"(c) class {c[1:].rstrip(';').replace('/', '.')}* in {name}")
    for e in ENTRY_POINTS:
        if dex_string(e) in data:
            findings.append(f"(c) seeding entry point {e} in {name}")
    for r in REMOVED_OVERRIDES:
        if dex_string(r) in data:
            findings.append(f"(e) removed trust override {r} in {name}")
    if ARM_AT[0].encode() in data:   # (d) only while the class itself ships
        code = disasm(data)
        if ARM_AT not in code:
            findings.append(f"(d) {ARM_AT[0][1:-1].replace('/', '.')} ships in {name} without {ARM_AT[1]}: no gate to read")
        elif not arm_gate_ok(code[ARM_AT]):
            findings.append(f"(d) {ARM_AT[1]} in {name} no longer tests ApplicationInfo.flags & FLAG_DEBUGGABLE")
        else:
            print(f"  (d) ok: {ARM_AT[1]} in {name} still tests ApplicationInfo.flags & FLAG_DEBUGGABLE")
    return findings


# Where the app's code and manifests sit. An APK: classes*.dex and AndroidManifest.xml at the root. An AAB: the same under
# EVERY module's folder, `<module>/dex/classes*.dex` and `<module>/manifest/AndroidManifest.xml` (base, and any feature or
# asset module), not base alone (1.2.0 audit, section C: a feature module's dex was never read).
APK_DEX = re.compile(r"classes\d*\.dex")
AAB_DEX = re.compile(r"[^/]+/dex/classes\d*\.dex")
AAB_MANIFEST = re.compile(r"[^/]+/manifest/AndroidManifest\.xml")
# (g) VerifierTiming's fixtures, at an APK's root assets/ or a bundle module's <module>/assets/
TIMING_ASSETS = re.compile(r"(?:[^/]+/)?assets/verifier-timing/.*")


def check(path, keys=None, disasm=disassemble, dev_app=False):
    keys = keys or seed_keys()
    findings, manifests, dexes = [], 0, 0
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if name == "AndroidManifest.xml":
                manifests += 1
                if axml_debuggable(z.read(name)):
                    findings.append(f"(a) {name}: android:debuggable is true")
            elif AAB_MANIFEST.fullmatch(name):
                manifests += 1
                if proto_debuggable(z.read(name)):
                    findings.append(f"(a) {name}: android:debuggable is true")
            elif APK_DEX.fullmatch(name) or AAB_DEX.fullmatch(name):
                dexes += 1
                findings += check_dex(name, z.read(name), keys, disasm, dev_app)
            elif TIMING_ASSETS.fullmatch(name):
                findings.append(f"(g) {name}: VerifierTiming's fixtures are in the store build")
    if not manifests:
        findings.append("(a) no AndroidManifest.xml found: cannot tell whether the build is debuggable")
    # Zero dex read is not a pass (1.2.0 audit, section C): an artifact with no dex where the app's code sits printed "ok"
    # with nothing scanned.
    if not dexes:
        findings.append("(b) no dex file found: nothing was scanned")
    return findings


def main():
    args = sys.argv[1:]
    dev_app = "--dev-app" in args
    args = [a for a in args if a != "--dev-app"]
    if len(args) != 1 or not args[0].endswith((".apk", ".aab")):
        sys.exit(__doc__)
    path = args[0]
    keys = seed_keys()
    findings = check(path, keys, dev_app=dev_app)
    if findings:
        print(f"FAIL {path}: {len(findings)} findings")
        for f in findings:
            print("  " + f)
        sys.exit(1)
    print(f"ok {path}: not debuggable; none of the {len(keys)} seeding keys, no seeding class or entry point, "
          f"none of the {len(REMOVED_OVERRIDES)} removed trust overrides"
          + ("" if dev_app else ", no build-time field") + ", no verifier-timing fixtures")


if __name__ == "__main__":
    main()
