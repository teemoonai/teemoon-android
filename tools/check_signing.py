#!/usr/bin/env python3
"""Which key signed a built app, against the id it installs as (the maintainer's call, 2026-12-18).

    python3 -I tools/check_signing.py app-release.apk --app-id ai.teemoon.dev --min-sdk 26 \\
        [--app-cert <sha256>] [--app-pubkey <sha256>] [--upload-cert <sha256>] [--upload-pubkey <sha256>] \\
        [--dev-cert <sha256>] [--dev-pubkey <sha256>] [--pin-checked ROLE]
    python3 -I tools/check_signing.py --describe ARTIFACT      (prints each signer's certificate and public-key digests)

The rule: the app key (the app-signing key, and the Play upload key with it) never signs anything installed as
ai.teemoon.dev, and the dev key never signs anything else. A dev install then needs only the dev key, and a leak of
the dev key can never become an update to the store app. app/build.gradle.kts runs this on every packaged release
variant (checkSigning<Variant>Apk/Bundle, run as soon as the package or sign task has written the file), with the
digests it reads from whatever keystores it was given; the build also refuses the wrong combination at configuration,
before anything is compiled. This is the second check, on the artifact's own bytes.

The release keys are ALWAYS known here, keystores or not: tools/signing_pins.json pins them by role (app-signing, upload,
dev; public fingerprints only) and is read on every run (tools/pixel_install.py passes no keys at all: the pins are all it has), so a machine without the release properties still recognises the app key, whether it comes as
the "dev key" or as a signer. A key is matched by its certificate's SHA-256 OR its public key's SHA-256 (the
SubjectPublicKeyInfo, as apksigner prints it): the same private key under a fresh self-signed certificate is the same key.

The dev app moved to its own key on 2026-12-19 (docs/DEV_BACKUP.md), and the one-build exception that let the app-signing
key sign the dev id for that move is gone with it: the app key never signs the dev id, with no flag that says otherwise.

The dev key is pinned under the role "dev". Pinned, a store id it signed is refused on every machine, dev keystore or not,
and the dev id takes no signer but the dev key; were the pin ever empty again, the check says so on every run and relies on
the dev keystore the build names. Until a pin is COMMITTED (in tools/signing_pins.json at HEAD, not only in the working
tree), one dev-key build is let through, to print the pin, and a second is refused: the pin lands in the same change that
makes the key.

--pin-checked ROLE (headless builds, the maintainer's call, 2026-12-19): the build names a keystore for ROLE but cannot
read it here, because its password is not on this machine (the app keystore's lives in the OS keychain and needs a
person). That key is then checked by its COMMITTED pin, which every run reads anyway, and the run prints that it was; a
role with no committed pin fails, so an unreadable keystore is never skipped silently. A keystore that IS readable is
still read by the build and passed by its digests (--app-cert, --dev-cert, ...), as before.

Exit 0 and "ok ..." when the rule holds; exit 1 and every finding otherwise. An unsigned artifact passes (it signs
nothing). An APK whose signature does not verify fails (apksigner verifies it). A bundle's signer is READ with the JDK's
keytool (`-printcert -rfc -jarfile`), which prints the signing certificates and does not verify the signature: a bundle
is jar-signed, and Play verifies it on upload. Prints fingerprints, never a password.
"""

import argparse
import base64
import hashlib
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

DEV_SUFFIX = ".dev"
PINS = pathlib.Path(__file__).resolve().parent / "signing_pins.json"
_SIG_BLOCK = b"APK Sig Block 42"
_V1_SIG = re.compile(r"META-INF/[^/]+\.(RSA|DSA|EC)$", re.IGNORECASE)
_PEM = re.compile(r"-----BEGIN CERTIFICATE-----(.+?)-----END CERTIFICATE-----", re.S)


def norm(fp):
    """A SHA-256 fingerprint in any spelling (keytool's colons, apksigner's lowercase hex) as lowercase hex digits."""
    return re.sub(r"[^0-9a-f]", "", (fp or "").lower())


class Keys:
    """One side's keys: certificate digests, public-key digests, and certificate-digest tails (a pin known by its end only)."""

    def __init__(self, certs=(), pubkeys=(), cert_suffixes=()):
        self.certs = {norm(c) for c in certs if c}
        self.pubkeys = {norm(k) for k in pubkeys if k}
        self.cert_suffixes = {norm(s) for s in cert_suffixes if s}

    def holds(self, cert, pubkey=None):
        cert, pubkey = norm(cert), norm(pubkey)
        return bool(cert and (cert in self.certs or any(cert.endswith(s) for s in self.cert_suffixes))
                    or pubkey and pubkey in self.pubkeys)

    def add(self, other):
        self.certs |= other.certs; self.pubkeys |= other.pubkeys; self.cert_suffixes |= other.cert_suffixes
        return self


ROLES = ("app-signing", "upload", "dev")


class Pins:
    """tools/signing_pins.json, by role. [app_signing]: the key the store app is signed with. [upload]: Play's upload key.
    Neither ever signs the dev id. [dev]: the dev key, once its digests are pinned; until then [dev_pinned] is False and
    the check says so on every run."""

    def __init__(self, app_signing, upload, dev):
        self.app_signing, self.upload, self.dev = app_signing, upload, dev

    def role(self, name):
        return {"app-signing": self.app_signing, "upload": self.upload, "dev": self.dev}[name]

    @property
    def app(self):
        return Keys().add(self.app_signing).add(self.upload)

    def pinned(self, name):
        k = self.role(name)
        return bool(k.certs or k.pubkeys or k.cert_suffixes)

    @property
    def dev_pinned(self):
        return self.pinned("dev")

    def add(self, other):
        self.app_signing.add(other.app_signing); self.upload.add(other.upload); self.dev.add(other.dev)
        return self


_DIGEST = re.compile(r"[0-9a-f]{64}")
_SUFFIX = re.compile(r"[0-9a-f]{10,63}")
SUFFIX_MIN = 10


def _pin(k, field, shape, what):
    """One pin field: null (or absent), or exactly [shape]. Anything else fails loud: a 63-digit pin matches nothing and
    would let its key through unnoticed, a number is no digest, and a short tail matches keys it was never meant to."""
    v = k.get(field)
    if v is None:
        return None
    if not isinstance(v, str) or not shape.fullmatch(v):
        raise ValueError(f"{k.get('role')}'s {field} {v!r} is not {what}")
    return v


def load_pins(path=None):
    """The pinned keys by role, from tools/signing_pins.json. [path] None reads the module's PINS
    when called, not when this module was imported, so the file is the one the caller pointed PINS at. A missing or
    unreadable file, a role this checker does not know, or a pin of the wrong shape fails: nothing is checked blind.
    certSha256 and publicKeySha256 are 64 lowercase hex digits or null; certSha256Suffix at least 10 of them, or null."""
    path = PINS if path is None else path
    try:
        data = json.loads(pathlib.Path(path).read_text())
        roles = {r: Keys() for r in ROLES}
        for k in data["keys"]:
            if not isinstance(k, dict) or k.get("role") not in roles:
                raise ValueError(f"the role {k.get('role') if isinstance(k, dict) else k!r}")
            hexd = "64 lowercase hex digits or null"
            roles[k["role"]].add(Keys([_pin(k, "certSha256", _DIGEST, hexd)], [_pin(k, "publicKeySha256", _DIGEST, hexd)],
                                      [_pin(k, "certSha256Suffix", _SUFFIX, f"{SUFFIX_MIN} to 63 lowercase hex digits or null")]))
    except (OSError, ValueError, KeyError, TypeError) as e:
        raise SystemExit(f"FAIL: the signing pins at {path} could not be read ({type(e).__name__}: {e}); nothing is checked blind")
    pins = Pins(roles["app-signing"], roles["upload"], roles["dev"])
    if not pins.app.certs and not pins.app.cert_suffixes:
        raise SystemExit(f"FAIL: {path} pins no release key")
    return pins


def verdict(app_id, signers, app, dev, dev_pin=None):
    """[signers]: (certificate digest, public-key digest or None) pairs. [app], [dev]: Keys. [dev_pin]: the PINNED dev role,
    once it is pinned (None before): the dev id is then signed by it and by nothing else, and a key the build names with
    --dev-cert is not the dev key there. Returns the findings."""
    signers = [(norm(c), norm(k)) for c, k in signers]
    findings = []
    if any(app.holds(c) for c in dev.certs) or (app.pubkeys & dev.pubkeys) or any(dev.holds(c) for c in app.certs):
        findings.append("the dev key and the app key are the same key: the dev keystore must hold its own key")
    if app_id.endswith(DEV_SUFFIX):
        crossed = [(c, k) for c, k in signers if app.holds(c, k)]
        if crossed:
            findings.append(f"{app_id} is signed with the app key; a dev build is signed with the dev key (-Pteemoon.signWith=dev)")
        # once the dev key is pinned, a key that is not it is refused too (a security re-review, 2026-12-18): before, a
        # dev-id build under any third key (a debug keystore, a stray one) passed this check
        # against the pinned role ONLY (round 7, 2026-12-18): a --dev-cert the build names does not make its key the dev key
        unknown = [s for s in signers if s not in crossed and not dev_pin.holds(*s)] if dev_pin is not None else []
        if unknown:
            findings.append(f"{app_id} is signed by {', '.join(c[:16] + '…' for c, _ in unknown)}, which is not the dev key: "
                            "a dev build is signed with the dev key (-Pteemoon.signWith=dev)")
    elif any(dev.holds(c, k) for c, k in signers):
        findings.append(f"{app_id} is signed with the dev key; the dev key signs {DEV_SUFFIX} builds only")
    return findings


def _git(*args, cwd):
    try:
        r = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        return None
    return r.stdout if r.returncode == 0 else None


def committed_pins(path=None):
    """The pins as COMMITTED: [path] (default PINS) read from HEAD of the repository it is in, or None when it is not in a
    git repository, has no HEAD, or is not tracked. A pin filled in the working tree and never committed is not one the
    next checkout has, so it does not count as pinned for the first-build rule (a re-review, 2026-12-18)."""
    path = pathlib.Path(PINS if path is None else path).resolve()
    top = _git("rev-parse", "--show-toplevel", cwd=path.parent)
    if not top:
        return None
    rel = path.relative_to(pathlib.Path(top.strip()).resolve()).as_posix()
    text = _git("show", f"HEAD:{rel}", cwd=path.parent)
    if text is None:
        return None
    f = pathlib.Path(tempfile.mkdtemp()) / "committed_pins.json"
    f.write_text(text)
    try:
        return load_pins(f)
    except SystemExit:
        return None
    finally:
        shutil.rmtree(f.parent, ignore_errors=True)


def records_dir():
    """Where the first dev-key build is recorded: the repository's git directory (shared by every
    worktree of the clone, so a second worktree is no fresh start), or .gradle/ outside git. A separate clone starts its own
    record; the committed pin is what holds across clones."""
    common = _git("rev-parse", "--path-format=absolute", "--git-common-dir", cwd=PINS.parent)
    return pathlib.Path(common.strip()) if common else PINS.parent.parent / ".gradle"


DEV_BUILDS_NAME = "teemoon-dev-key-builds.json"


def _sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def _one_artifact(record, artifact, signers, second):
    """The first artifact checked is recorded in [record] and passes, and so does the same file checked again (a rerun,
    pixel_install.py); any other is refused with [second]. A record that does not read is refused too. Returns findings."""
    digest = _sha256(artifact)
    try:
        seen = json.loads(record.read_text()) if record.exists() else None
    except (OSError, ValueError) as e:
        return [f"the record {record} does not read ({type(e).__name__}): nothing is let through on it"]
    if seen is None:
        record.parent.mkdir(parents=True, exist_ok=True)
        record.write_text(json.dumps({"artifactSha256": digest, "signers": [list(s) for s in signers]}) + "\n")
        return []
    if isinstance(seen, dict) and seen.get("artifactSha256") == digest:
        return []
    return [second]


def first_dev_key_build(artifact, dev_signers, record=None):
    """While the dev pin is not committed, a dev build signed by the dev key prints the values the pin needs, and the FIRST
    such artifact is recorded in [record] (default: records_dir()): the same file checked again passes, any other dev-key
    build is refused until the dev role in tools/signing_pins.json is filled AND committed. So the pin lands in the change
    that makes the key, and from then on a store id it signs is refused on every machine. Returns the findings."""
    if not dev_signers:
        return []
    for cert, key in dev_signers:
        print(f"the dev key's pin (tools/signing_pins.json, role \"dev\"):\ncertSha256 {cert}\npublicKeySha256 {key}")
    record = pathlib.Path(record) if record else records_dir() / DEV_BUILDS_NAME
    return _one_artifact(record, artifact, dev_signers,
                         "a second dev-key build while the dev key's pin is not committed: pin the dev key first (put the "
                         "certSha256 and publicKeySha256 above into the role \"dev\" of tools/signing_pins.json and commit it, "
                         "docs/DEV_BACKUP.md, 'Make the key')")


def _run(cmd):
    return subprocess.run(cmd, capture_output=True, text=True)


def _keytool(keytool=None):
    return keytool or os.environ.get("KEYTOOL") or shutil.which("keytool") or "keytool"


def _tlv(b, i):
    """(tag, content start, content length) of the DER element at [i]."""
    tag, n = b[i], b[i + 1]
    i += 2
    if n & 0x80:
        width = n & 0x7F
        n = int.from_bytes(b[i:i + width], "big")
        i += width
    return tag, i, n


def public_key_digest(cert_der):
    """SHA-256 of an X.509 certificate's SubjectPublicKeyInfo (what apksigner calls the public key SHA-256 digest)."""
    _, at, _ = _tlv(cert_der, 0)            # Certificate
    _, at, _ = _tlv(cert_der, at)           # tbsCertificate
    tag, start, n = _tlv(cert_der, at)
    if tag == 0xA0:                         # [0] version
        at = start + n
    for _ in range(5):                      # serial, signature algorithm, issuer, validity, subject
        _, start, n = _tlv(cert_der, at)
        at = start + n
    tag, start, n = _tlv(cert_der, at)
    if tag != 0x30:
        raise ValueError("no public key in the certificate")
    return hashlib.sha256(cert_der[at:start + n]).hexdigest()


def _pem_digests(text):
    out = []
    for body in _PEM.findall(text):
        der = base64.b64decode("".join(body.split()))
        out.append((hashlib.sha256(der).hexdigest(), public_key_digest(der)))
    return out


def keystore_digests(store, password, alias, keytool=None):
    """(certificate SHA-256, public-key SHA-256) of a keystore entry (for tests; the build reads it with java.security.KeyStore)."""
    r = _run([_keytool(keytool), "-exportcert", "-rfc", "-keystore", str(store), "-storepass", password, "-alias", alias])
    found = _pem_digests(r.stdout)
    if r.returncode != 0 or len(found) != 1:
        raise SystemExit(f"FAIL: could not read the certificate of {alias} in {store}")
    return found[0]


def keystore_fingerprint(store, password, alias, keytool=None):
    return keystore_digests(store, password, alias, keytool)[0]


def _is_signed_apk(path):
    with open(path, "rb") as f:
        if _SIG_BLOCK in f.read():
            return True
    with zipfile.ZipFile(path) as z:
        return any(_V1_SIG.search(n) for n in z.namelist())


def apksigner_signers(stdout):
    """(certificate digest, public-key digest) pairs from `apksigner verify -v --print-certs`. The label differs by
    build-tools version ("Signer #1 certificate ..." in 36, "V2 Signer: certificate ..." in 37); a certificate and its
    key are paired by it. A source stamp is not a signer."""
    def by_label(what):
        return {label: digest for label, digest in re.findall(rf"^([^:\n]*Signer[^:\n]*?):? {what} SHA-256 digest:\s*([0-9a-f]+)", stdout, re.M)
                if "Source Stamp" not in label}
    certs, keys = by_label("certificate"), by_label("public key")
    if not certs or set(certs) != set(keys):
        said = [l for l in stdout.splitlines() if "SHA-256" in l or "Signer" in l][:4] or stdout.strip().splitlines()[:4]
        raise ValueError(f"apksigner printed no signer's certificate and public key: {said}")
    return sorted({(norm(certs[n]), norm(keys[n])) for n in certs})


def signers(path, min_sdk, apksigner=None, keytool=None):
    """(certificate digest, public-key digest) of each signer of [path]; [] for an unsigned artifact. Raises on a bad one."""
    path = str(path)
    if path.endswith(".apk"):
        if not _is_signed_apk(path):
            return []
        tool = apksigner or os.environ.get("APKSIGNER")
        if not tool:
            raise SystemExit("FAIL: no apksigner ($APKSIGNER): the signer of an APK is not read without it")
        # -v adds each signer's public-key digests
        r = _run([tool, "verify", "-v", "--print-certs", "--min-sdk-version", str(min_sdk), path])
        if r.returncode != 0:
            raise ValueError(f"the signature does not verify: {(r.stdout + r.stderr).strip().splitlines()[-1:]}")
        return apksigner_signers(r.stdout)
    # a bundle: keytool READS the signing certificates; it does not verify the signature (see the docstring)
    r = _run([_keytool(keytool), "-printcert", "-rfc", "-jarfile", path])
    if "Not a signed jar file" in r.stdout:
        return []
    try:
        found = sorted(set(_pem_digests(r.stdout)))
    except (ValueError, IndexError) as e:
        raise ValueError(f"a signing certificate does not parse ({type(e).__name__})")
    if r.returncode != 0 or not found:
        raise ValueError("keytool read no signing certificate from the bundle")
    return found


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("artifact")
    p.add_argument("--describe", action="store_true", help="print each signer's digests and exit")
    p.add_argument("--app-id")
    p.add_argument("--min-sdk", type=int, default=26)
    p.add_argument("--app-cert", action="append", default=[])
    p.add_argument("--app-pubkey", action="append", default=[])
    p.add_argument("--upload-cert", action="append", default=[], help="the upload key: an app key")
    p.add_argument("--upload-pubkey", action="append", default=[])
    p.add_argument("--dev-cert", action="append", default=[])
    p.add_argument("--dev-pubkey", action="append", default=[])
    p.add_argument("--pins", action="append", default=[], help="another pins file, read IN ADDITION to tools/signing_pins.json")
    p.add_argument("--pins-file", help="the pins file read IN PLACE of tools/signing_pins.json (the tests' own throwaway keys; "
                                       "the build and pixel_install.py never pass it)")
    p.add_argument("--pin-checked", action="append", default=[], choices=ROLES,
                   help="a keystore the build names for ROLE but cannot read here (no password on this machine): its key is "
                        "checked by the role's COMMITTED pin, and a role with none fails")
    p.add_argument("--dev-builds", help="while the dev pin is not committed: where the first dev-key build is recorded "
                                        f"(default: {DEV_BUILDS_NAME} in the repository's git directory)")
    a = p.parse_args(argv)
    if a.describe:
        for cert, key in signers(a.artifact, a.min_sdk):
            print(f"certSha256 {cert}\npublicKeySha256 {key}")
        return 0
    if not a.app_id:
        p.error("--app-id is required")
    base = pathlib.Path(a.pins_file) if a.pins_file else PINS
    pins = load_pins(base)
    for extra in a.pins:
        pins.add(load_pins(extra))
    pins.app_signing.add(Keys(a.app_cert, a.app_pubkey))
    pins.upload.add(Keys(a.upload_cert, a.upload_pubkey))
    # the pins files' own dev role, read before the build's --dev-cert joins it: "pinned" means pinned, not named
    dev_pin_set = pins.dev_pinned
    pinned_dev = Keys().add(pins.dev) if dev_pin_set else None
    if not dev_pin_set:
        print("WARNING: the dev key is not pinned (role \"dev\" in tools/signing_pins.json is empty): a store build signed by it "
              "is caught only where the build names the dev keystore. Pin it with --describe (docs/DEV_BACKUP.md).")
    committed = committed_pins(base)
    dev_committed = bool(committed and committed.dev_pinned)
    if pins.dev_pinned and not dev_committed:
        print("WARNING: the dev key's pin is not committed (tools/signing_pins.json at HEAD has no dev role): one dev-key "
              "build is let through until it is; commit the pin with the change that makes the key.")
    # a named keystore this machine cannot open is checked by the role's committed pin, never skipped: say which, and fail
    # a role that has none (headless builds, the maintainer's call, 2026-12-19)
    unchecked = []
    for role in dict.fromkeys(a.pin_checked):
        if committed and committed.pinned(role):
            k = committed.role(role)
            said = [f"certSha256 {c[:16]}…" for c in sorted(k.certs)] + [f"publicKeySha256 {c[:16]}…" for c in sorted(k.pubkeys)] \
                + [f"certSha256 tail {c}" for c in sorted(k.cert_suffixes)]
            print(f"the {role} keystore the build names was not read here (its password is not on this machine): its key is "
                  f"checked by the committed {role} pin ({', '.join(said)})")
        else:
            unchecked.append(f"the {role} keystore the build names was not read here (its password is not on this machine), and "
                             f"the {role} role has no committed pin in {base}: its key is not checked blind")
    named_dev = Keys(a.dev_cert, a.dev_pubkey)
    app, dev = pins.app, pins.dev.add(named_dev)
    try:
        found = signers(a.artifact, a.min_sdk)
        findings = unchecked + verdict(a.app_id, found, app, dev, dev_pin=pinned_dev)
    except ValueError as e:
        found, findings = [], unchecked + [str(e)]
    if not findings and not dev_committed and a.app_id.endswith(DEV_SUFFIX):
        findings = first_dev_key_build(a.artifact, [s for s in found if (pinned_dev or dev).holds(*s)], a.dev_builds)
    if findings:
        print(f"FAIL {a.artifact} ({a.app_id}): {len(findings)} findings")
        for f in findings:
            print("  " + f)
        return 1
    who = ", ".join(c[:16] + "…" for c, _ in found) or "unsigned"
    print(f"ok {a.artifact} ({a.app_id}): signed by {who}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
