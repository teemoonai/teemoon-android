#!/usr/bin/env python3
"""near.ai's verifier assets are in a packaged APK or AAB, at their pins (#137, docs/JSENGINE_VERIFIER_DESIGN.md section 6).

The modules run in Jetpack JavaScriptEngine. What the app must carry, as Java resources under ai/teemoon/nearai/verifier/, is:
the two pinned modules, the pinned glue (verifier-glue.js) and the six engine self-test requests (self-test/*.json). A build
missing one, or carrying one off its pin, is couldn't-check on every phone, so it fails here. The pins are read from the SDK's own
sources (VerifierModule.kt and VerifierGlue.kt under --sdk): one source.

Usage: check_verifier_assets.py --sdk vendor/nearai-inference-sdk-mobile/kotlin/verifier/src/main/kotlin APP.apk|APP.aab [...]
Exit 0 when every artifact carries every asset at its pin; 1 otherwise, naming each finding. Standard library only.
"""
import argparse
import hashlib
import pathlib
import re
import sys
import zipfile

PACKAGE = "ai/teemoon/nearai/verifier/"


def pins(sdk):
    """{resource path under PACKAGE: sha256} from the SDK's sources."""
    src = pathlib.Path(sdk) / "ai/teemoon/nearai/verifier"
    module = (src / "VerifierModule.kt").read_text()
    glue = (src / "VerifierGlue.kt").read_text()
    found = {}
    for name, sha in re.findall(r'"([a-z0-9-]+\.wasm)", "([0-9a-f]{64})"', module):
        found[name] = sha
    for name, sha in re.findall(r'SelfTestVector\.of\(\s*"([a-z0-9.-]+)",\s*requestSha256 = "([0-9a-f]{64})"', module):
        found[f"self-test/{name}.json"] = sha
    m = re.search(r'val SHA256 = "([0-9a-f]{64})"', glue)
    if m:
        found["verifier-glue.js"] = m.group(1)
    return found


def check(artifact, expected):
    """The findings for one artifact; empty when every asset is present at its pin."""
    findings = []
    with zipfile.ZipFile(artifact) as z:
        names = z.namelist()
        # an APK keeps Java resources at the root; an AAB under base/root/
        prefix = "base/root/" if any(n.startswith("base/root/") for n in names) else ""
        for path, sha in sorted(expected.items()):
            entry = prefix + PACKAGE + path
            if entry not in names:
                findings.append(f"{artifact}: {entry} is missing")
                continue
            actual = hashlib.sha256(z.read(entry)).hexdigest()
            if actual != sha:
                findings.append(f"{artifact}: {entry} has sha256 {actual}, pinned {sha}")
    return findings


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--sdk", required=True)
    parser.add_argument("artifacts", nargs="+")
    args = parser.parse_args(argv)
    expected = pins(args.sdk)
    # two modules, the glue, six self-test requests: fewer means the sources moved and this check would pass on nothing
    if len(expected) != 9:
        print(f"check_verifier_assets: read {len(expected)} pins from {args.sdk}, expected 9: {sorted(expected)}")
        return 1
    findings = [f for a in args.artifacts for f in check(a, expected)]
    for f in findings:
        print(f"FINDING {f}")
    if not findings:
        print(f"check_verifier_assets: {len(expected)} assets at their pins in {', '.join(args.artifacts)}")
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
