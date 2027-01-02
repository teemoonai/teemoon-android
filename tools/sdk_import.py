#!/usr/bin/env python3
"""The app builds near.ai's SDK from vendor/inference-sdk, a submodule at one commit, with nothing changed in it or beside it.

    python3 -I tools/sdk_import.py
"""
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SDK = "vendor/inference-sdk"
MODULES = ["nearai-sdk", "nearai-sdk-okhttp", "nearai-sdk-testing", "nearai-verifier", "nearai-verifier-android", "sigstore"]


def git(repo, *args):
    return subprocess.run(["git", "-C", str(repo), *args], capture_output=True, check=True, text=True).stdout


def findings(root=ROOT):
    entry = git(root, "ls-tree", "HEAD", SDK).split()
    if entry[:2] != ["160000", "commit"]:
        return [f"{SDK} is not a submodule"]
    if not (root / SDK / ".git").exists():
        return [f"{SDK} is empty: git submodule update --init"]
    found = []
    actual = git(root / SDK, "rev-parse", "HEAD").strip()
    if actual != entry[2]:
        found.append(f"{SDK} is at {actual}, not at {entry[2]}")
    edited = git(root / SDK, "status", "--porcelain", "--ignored", "--untracked-files=all").splitlines()
    found += [f"{SDK} is not as committed: {line}" for line in edited]
    for module in MODULES:
        for source in (root / module / "src").glob("*"):
            if not source.name.startswith(("test", "androidTest")):
                found += [f"{f.relative_to(root)} would be built into the SDK" for f in sorted(source.rglob("*")) if f.is_file()]
    return found


if __name__ == "__main__":
    problems = findings()
    print("\n".join(problems) or f"{SDK} is {git(ROOT, 'ls-tree', 'HEAD', SDK).split()[2]}")
    sys.exit(1 if problems else 0)
