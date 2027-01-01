#!/usr/bin/env python3
"""The app's copy of the near.ai inference SDK is one named commit of it, byte for byte.

    python3 -I tools/vendor_sdk.py check                                 the committed copy, and the files on disk, against vendor/nearai-inference-sdk.json
    python3 -I tools/vendor_sdk.py check --sdk ../sdk                    the same, and that file against the SDK's own repository
    python3 -I tools/vendor_sdk.py take --sdk ../sdk --commit <sha>      replaces the copy and writes that file

The record holds git's own object id of every path taken. An id names the bytes, the names and the modes under it, so `check`
needs no access to the SDK's repository. The record could be edited with the copy: `--sdk` is for whoever reviews a change of it. Nothing in the copy is edited: a fix goes into the SDK and comes back with `take`.
"""
import argparse
import io
import json
import pathlib
import shutil
import subprocess
import sys
import tarfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
COPY = "vendor/nearai-inference-sdk-mobile"
RECORD = "vendor/nearai-inference-sdk.json"
PATHS = [
    "LICENSE", "examples/example-kotlin", "kotlin", "test-fixtures",
    "go/internal/dcap/LICENSE", "go/internal/dcap/dcap.wasm", "go/internal/dcap/testdata", "go/internal/snp_tdx_verifier/snp-tdx-verifier.wasm",
    "rs/src/dstack/fixtures", "rs/src/snp/turin-ask.der", "tools/snp-tdx-verifier-wasm/THIRD_PARTY_NOTICES",
]


def git(repo, *args):
    return subprocess.run(["git", "-C", str(repo), *args], capture_output=True, check=True).stdout


def ids(repo, commit, prefix=""):
    return {path: git(repo, "rev-parse", "--verify", f"{commit}:{prefix}{path}").decode().strip() for path in PATHS}


MODULES = ["nearai-sdk", "nearai-sdk-okhttp", "nearai-sdk-testing", "nearai-verifier", "nearai-verifier-android", "sigstore"]


def findings(root=ROOT, commit="HEAD", sdk=None):
    record = json.loads((root / RECORD).read_text())
    if sorted(record["paths"]) != sorted(PATHS):
        return [f"{RECORD} does not name the paths this tool takes"]
    found = []
    for path, recorded in record["paths"].items():
        try:
            actual = git(root, "rev-parse", "--verify", f"{commit}:{COPY}/{path}").decode().strip()
        except subprocess.CalledProcessError:
            actual = "missing"
        if actual != recorded:
            found.append(f"{COPY}/{path} is not the SDK's at {record['commit'][:8]}: {actual[:12]}, recorded {recorded[:12]}")
    listed = git(root, "ls-tree", "-r", "--name-only", commit, COPY + "/").decode().splitlines()
    extra = [f for f in listed if not any(f == f"{COPY}/{p}" or f.startswith(f"{COPY}/{p}/") for p in PATHS)]
    found += [f"{f} is in the copy and not in the SDK's paths" for f in extra]
    edited = git(root, "status", "--porcelain", "--ignored", "--untracked-files=all", "--", COPY, RECORD).decode().splitlines()
    found += [f"not as committed: {line}" for line in edited]
    for module in MODULES:
        for source in sorted((root / module / "src").glob("*")):
            if not source.name.startswith(("test", "androidTest")):
                found += [f"{f.relative_to(root)} would be built into the SDK beside the copy" for f in sorted(source.rglob("*")) if not f.is_dir()]
    if sdk and ids(sdk, record["commit"]) != record["paths"]:
        found.append(f"{RECORD} is not what the SDK's repository has at {record['commit'][:8]}")
    return found


def take(sdk, commit, root=ROOT):
    commit = git(sdk, "rev-parse", "--verify", f"{commit}^{{commit}}").decode().strip()
    archive = git(sdk, "archive", "--format=tar", commit, *PATHS)
    copy = root / COPY
    if copy.exists():
        shutil.rmtree(copy)
    copy.mkdir(parents=True)
    with tarfile.open(fileobj=io.BytesIO(archive)) as tar:
        tar.extractall(copy, filter="data")
    record = {"repository": "nearai-inference-sdk-mobile", "commit": commit, "paths": ids(sdk, commit)}
    (root / RECORD).write_text(json.dumps(record, indent=2) + "\n")
    git(root, "add", "--force", "--all", COPY, RECORD)
    return commit


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("check").add_argument("--sdk")
    taking = commands.add_parser("take")
    taking.add_argument("--sdk", required=True)
    taking.add_argument("--commit", required=True)
    args = parser.parse_args(argv)
    if args.command == "take":
        print(f"{COPY} is {take(pathlib.Path(args.sdk), args.commit)}. Commit it, then run check.")
        return 0
    found = findings(sdk=args.sdk)
    for line in found:
        print(line)
    if not found:
        print(f"{COPY} is the SDK at {json.loads((ROOT / RECORD).read_text())['commit']}")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
