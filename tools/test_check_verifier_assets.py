#!/usr/bin/env python3
"""check_verifier_assets.py's own test: a complete APK and AAB pass; a missing asset, an asset off its pin, and sources it cannot
read pins from each fail. Standard library only: python3 -I tools/test_check_verifier_assets.py"""
import contextlib
import io
import pathlib
import sys
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
import check_verifier_assets as c  # noqa: E402

SDK = ROOT / "vendor/nearai-inference-sdk-mobile/kotlin/verifier/src/main/kotlin"
RES = ROOT / "vendor/nearai-inference-sdk-mobile/engine-glue"
WASM = ROOT / "vendor/nearai-inference-sdk-mobile/wasm"


def assets():
    out = {}
    for path in c.pins(SDK):
        out[path] = (WASM / path).read_bytes() if path.endswith(".wasm") else (RES / path).read_bytes()
    return out


def pack(path, prefix, files):
    with zipfile.ZipFile(path, "w") as z:
        z.writestr(prefix + "classes.dex", b"dex")
        for name, data in files.items():
            z.writestr(prefix + c.PACKAGE + name, data)


def run(*args):
    with contextlib.redirect_stdout(io.StringIO()) as out:
        rc = c.main([str(a) for a in args])
    return rc, out.getvalue()


def main():
    failures = []
    expect = lambda ok, label: None if ok else failures.append(label)
    expect(len(c.pins(SDK)) == 9, "nine pins read from the SDK's sources")
    with tempfile.TemporaryDirectory() as d:
        d = pathlib.Path(d)
        good = assets()
        pack(d / "app.apk", "", good)
        pack(d / "app.aab", "base/root/", good)
        expect(run("--sdk", SDK, d / "app.apk", d / "app.aab")[0] == 0, "a complete APK and AAB pass")
        for missing in sorted(good):
            pack(d / "missing.apk", "", {k: v for k, v in good.items() if k != missing})
            rc, out = run("--sdk", SDK, d / "missing.apk")
            expect(rc == 1 and "is missing" in out and missing in out, f"missing {missing} fails")
        for changed in sorted(good):
            files = dict(good)
            files[changed] = files[changed][:-1] + bytes([files[changed][-1] ^ 1])
            pack(d / "changed.apk", "", files)
            rc, out = run("--sdk", SDK, d / "changed.apk")
            expect(rc == 1 and "pinned" in out and changed in out, f"{changed} off its pin fails")
        (d / "empty/ai/teemoon/nearai/verifier").mkdir(parents=True)
        for f in ("VerifierModule.kt", "VerifierGlue.kt"):
            (d / "empty/ai/teemoon/nearai/verifier" / f).write_text("")
        expect(run("--sdk", d / "empty", d / "app.apk")[0] == 1, "no pins read is a failure, not a pass")
    for f in failures:
        print("FAIL", f)
    print("test_check_verifier_assets:", "FAILED" if failures else "ok")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
