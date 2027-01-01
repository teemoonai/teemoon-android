#!/usr/bin/env python3
# ports: tools/test_self_verify_script.py (iOS v1.3.2; iOS). It runs the KOTLIN generator's script through
#        tools/render_self_verify.py:   python3 tools/test_self_verify_script.py
#        android leads since 2026-12-23 (no key on a report request, the start script, the compose reader, the launcher's index held to the app's rules): iOS port pending (1.2.2)
"""The self-verify script, RUN — not read.

Its Swift tests assert on the generated TEXT (58 `script.contains(...)` at the
time of writing) and nothing anywhere executed it. So when near.ai's gateway
began requiring authentication, every run reported the gateway half as failed
— and, worse, read the resulting ABSENCE of evidence as CHANGED evidence:
"code identity AND signing key both changed since your session — unexpected;
treat with suspicion", printed at a service that had done nothing. A trust
tool that cries wolf costs more than one with a gap, and 58 green assertions
had nothing to say about it (both fixed 2026-08-22).

These run the rendered script against fixture responses, offline, and assert
the tallies. The false-alarm cases are the point.

`SelfVerifyOverTheWire` goes further: it runs the file as a person does, as a
process of its own, against a server on this machine that answers with what
near.ai was recorded answering. Nothing leaves the machine: the script's https
requests are sent to that server as their proxy, which refuses them.
"""

import ast
import base64
import contextlib
import gzip
import hashlib
import http.server
import io
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import threading
import types
import unittest
import urllib.error

from render_self_verify import render

#: The fixture's compose documents, and the hashes the enclaves "attest" to
#: them. Section 3 re-hashes each manifest and compares, so these pairs have to
#: be REAL — and the session below has to carry the same hashes, or section 2
#: reports a change the fixture never made. The test owns both sides.
GATEWAY_MANIFEST = ("services:\n  cloud-api:\n"
                    "    image: nearaidev/cloud-api@sha256:" + "ab" * 32 + "\n")
MODEL_MANIFEST = ("services:\n  proxy:\n"
                  "    image: nearaidev/vllm-proxy-rs@sha256:" + "cd" * 32 + "\n"
                  "  nginx:\n"
                  "    image: nginx@sha256:" + "ee" * 32 + "\n")
GATEWAY_SHA = hashlib.sha256(GATEWAY_MANIFEST.encode()).hexdigest()
MODEL_SHA = hashlib.sha256(MODEL_MANIFEST.encode()).hexdigest()

GATEWAY_SIGNER = "0xaaaa000000000000000000000000000000000001"
MODEL_SIGNER = "0xbbbb000000000000000000000000000000000002"
MRTD = "d0" + "0" * 94
OS_IMAGE = "os" + "0" * 62
ED25519 = "ed" + "0" * 62

SESSION = f'''SESSION = {{
    "captured_at":             "2026-01-01T00:00:00Z",
    "model":                   "test/model-1",
    "gateway_base":            "https://gateway.example/v1",
    "direct_base":             "https://model.example/v1",
    "gateway_signing_address": "{GATEWAY_SIGNER}",
    "gpu_signing_address":     "{MODEL_SIGNER}",
    "compose_hash":            "{GATEWAY_SHA}",
    "gpu_node_compose_hash":   "{MODEL_SHA}",
    "model_ed25519_pubkey":    "{ED25519}",
    "model_pq_key":            None,
    "mrtd":                    "{MRTD}",
    "os_image_hash":           "{OS_IMAGE}",
}}
'''


def gateway_report(*, signing=GATEWAY_SIGNER, compose=None, mrtd=MRTD,
                   os_image=OS_IMAGE, manifest=None):
    """The gateway's report, matching the session unless a test says otherwise."""
    return {
        "signing_address": signing,
        "info": {
            "app_compose": manifest if manifest is not None else GATEWAY_MANIFEST,
            "compose_hash": compose if compose is not None else GATEWAY_SHA,
            "tcb_info": {"mrtd": mrtd},
            "os_image_hash": os_image,
            "model_name": "test/model-1",
        },
    }


def model_report(*, signing=MODEL_SIGNER, compose=None, manifest=None):
    """The model host's report."""
    return {
        "signing_address": signing,
        "info": {
            "app_compose": manifest if manifest is not None else MODEL_MANIFEST,
            "compose_hash": compose if compose is not None else MODEL_SHA,
            "model_name": "test/model-1",
        },
    }


class Service:
    """Stands in for the network. Every fetch the script makes lands here."""

    def __init__(self, gateway=None, model_host=None, gateway_status=None,
                 ed25519=ED25519, list_status=None, github=503, reason="nope"):
        self.gateway = gateway
        self.model_host = model_host
        self.gateway_status = gateway_status
        #: The E2EE key the session encrypted to, echoed on an ed25519 fetch.
        self.ed25519 = ed25519
        #: The answer to the gateway's `?model=` list alone, and GitHub's.
        self.list_status = list_status
        self.github = github
        #: The words of a refusal's status line: the server's own.
        self.reason = reason
        self.keyed = []

    def urlopen(self, req, timeout=None):
        url = req.full_url if hasattr(req, "full_url") else str(req)
        if any("authorization" in k.lower() or "key" in k.lower()
               for k in getattr(req, "headers", {})):
            self.keyed.append(url)
        if "gateway.example" in url:
            listed = "&model=" in url
            status = self.gateway_status or (listed and self.list_status)
            if status:
                raise urllib.error.HTTPError(url, status, self.reason, {}, None)
            payload = self.gateway
            if listed and payload is not None:
                payload = {"gateway_attestation": payload,
                           "model_attestations": [self.model_host or {}]}
        elif "model.example" in url:
            payload = self.model_host
        elif self.github == 200:
            answer = io.BytesIO(b"{}")
            answer.status = 200
            return contextlib.closing(answer)
        else:
            # GitHub provenance / raw YAML: unavailable, which the script must
            # report as "no evidence either way" rather than as a failure.
            raise urllib.error.HTTPError(url, 503, "unavailable", {}, None)
        if payload is None:
            raise urllib.error.HTTPError(url, 404, "absent", {}, None)
        # The nonce echo: the script checks its nonce appears in the response.
        nonce = url.split("nonce=")[1].split("&")[0]
        echoed = {**payload, "nonce": nonce}
        # An ed25519 fetch is how the script finds the model's E2EE key.
        if "signing_algo=ed25519" in url:
            echoed["signing_address_ed25519"] = self.ed25519
        return contextlib.closing(io.BytesIO(json.dumps(echoed).encode()))


def run(service, *, api_key=None, session=SESSION, full=False):
    """Execute the rendered script's `main()` against `service`.

    `urlopen` is patched on the module the script imported, and restored: the
    script holds `urllib` itself, so a leaked patch would follow the process
    into the next test.
    """
    namespace = {"__name__": "selfverify_under_test"}
    exec(compile(render(session), "teemoon_verify.py", "exec"), namespace)
    namespace["API_KEY"] = api_key or ""
    # `--full` clones and runs near.ai's verifier: SelfVerifyOverTheWire's
    namespace["run_full_suite"] = lambda: None
    saved_argv, sys.argv = sys.argv, ["teemoon_verify.py"] + ["--full"] * full
    urllib_module = namespace["urllib"]
    original = urllib_module.request.urlopen
    urllib_module.request.urlopen = service.urlopen
    # Section 5 opens a REAL socket to read the live TLS key off the wire,
    # which is the one check that cannot be faked into a fixture without also
    # faking a certificate. Denying it `cryptography` sends it down its own
    # documented skip path, which keeps this suite hermetic and exercises that
    # path. The binding itself is covered by a keyed manual run (verified
    # on 2026-08-22, which reported that the live TLS key of the same connection matches the attested
    # fingerprint) and by `--full`.
    denied = types.ModuleType("cryptography")
    denied.__getattr__ = lambda name: (_ for _ in ()).throw(ImportError(name))
    saved_crypto = sys.modules.get("cryptography")
    sys.modules["cryptography"] = denied
    try:
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            namespace["main"]()
        return namespace["counts"], out.getvalue()
    finally:
        urllib_module.request.urlopen = original
        sys.argv = saved_argv
        if saved_crypto is None:
            sys.modules.pop("cryptography", None)
        else:
            sys.modules["cryptography"] = saved_crypto


class SelfVerifyBehaviour(unittest.TestCase):

    def test_an_unchanged_service_passes_and_checks_the_measurements(self):
        service = Service(gateway=gateway_report(), model_host=model_report())
        counts, text = run(service, api_key="key")
        self.assertEqual(counts["failed"], 0, text)
        self.assertIn("gateway signing key is the one your session verified", text)
        # The measurements it PRINTS are measurements it CHECKS.
        self.assertIn("gateway TDX measurement (MRTD) is the one your session", text)
        self.assertIn("guest OS image the gateway reports is the one your session", text)

    def test_a_refused_gateway_is_not_checked_instead_of_crying_wolf(self):
        service = Service(gateway_status=401, model_host=model_report())
        counts, text = run(service)
        self.assertEqual(counts["failed"], 0, text)
        self.assertIn("near.ai refused the gateway report without a key (HTTP 401) — not checked", text)
        self.assertIn("not checked", text)
        # The regression this file exists for.
        self.assertNotIn("treat with suspicion", text)
        self.assertNotIn("changed since your session", text)

    def test_the_summary_does_not_call_an_unchecked_gateway_checked_out(self):
        # 2026-09-01: a keyless --full run printed "13 passed · 0 failed ·
        # 12 skipped — everything checked out" with the whole gateway (the path
        # teemoon encrypts through) unchecked. Skips a remedy could turn into
        # real checks must show up in the verdict.
        service = Service(gateway_status=401, model_host=model_report())
        counts, text = run(service)
        self.assertNotIn("every check that ran passed", text)
        self.assertNotIn("everything checked out", text)
        self.assertIn("nothing failed", text)
        # gateway report + signing key + compose hash + MRTD + OS image
        self.assertGreaterEqual(counts["unchecked"], 5, text)
        # A key would change nothing here, so none is asked for.
        self.assertNotIn("NEARAI_CLOUD_API_KEY", text)

    def test_by_design_skips_do_not_count_as_unchecked(self):
        # The gateway is checked. What remains unchecked is exactly
        # what a remedy could still run: the harness denies cryptography (1),
        # --full is not passed (1), and the fixture's GitHub answers 503 for
        # both near.ai images (2). The third-party nginx skip and the fixture's
        # missing compose_up action have no remedy and must not be counted.
        service = Service(gateway=gateway_report(), model_host=model_report())
        counts, text = run(service, api_key="key")
        self.assertEqual(counts["failed"], 0, text)
        self.assertIn("nginx@eeeeeeeeeeee…: third-party base image", text)
        self.assertEqual(counts["unchecked"], 4, text)
        self.assertEqual(counts["skipped"], 6, text)
        self.assertNotIn("NEARAI_CLOUD_API_KEY", text.split("summary", 1)[1])

    def test_no_request_carries_the_key_when_there_is_one(self):
        service = Service(gateway=gateway_report(), model_host=model_report())
        run(service, api_key="key")
        self.assertEqual(service.keyed, [], "a request carried a key before anything was verified")

    def test_a_refusal_is_not_checked_with_a_key_too(self):
        for status in (401, 403):
            service = Service(gateway_status=status, model_host=model_report())
            counts, text = run(service, api_key="key")
            self.assertEqual(counts["failed"], 0, text)
            self.assertIn(f"without a key (HTTP {status}) — not checked", text)
            self.assertNotIn("gateway report fetched", text)

    def test_a_refused_list_leaves_the_gateway_checked(self):
        # The gateway's own report is a request of its own, as it is in the
        # app: near.ai wanting a key for the model's list costs only the list.
        def answers(**gateway):
            return run(Service(gateway=gateway_report(**gateway), model_host=model_report(signing="0xother"),
                               list_status=401, ed25519="other"))
        counts, text = answers()
        self.assertEqual(counts["failed"], 0, text)
        self.assertIn("near.ai refused the model list report without a key", text)
        self.assertIn("gateway signing key is the one your session verified", text)
        self.assertIn("gateway TDX measurement (MRTD) is the one your session", text)
        # The host may be another machine than the session's; only the list could say.
        self.assertIn("gpu node signing key not checked — the model list report", text)
        self.assertIn("so the E2EE key is not checked", text)
        # ...and a gateway that did change is not excused by the missing list.
        counts, text = answers(signing="0xdead" + "0" * 35)
        self.assertIn("gateway signing key changed since your session", text)
        self.assertGreater(counts["failed"], 0, text)

    def test_the_last_line_claims_only_what_ran(self):
        # Everything that can run ran: --full, GitHub answers, and a session
        # with no direct host has no certificate to look at.
        session = SESSION.replace('"https://model.example/v1"', "None")
        def last(manifest, session=session):
            sha = hashlib.sha256(manifest.encode()).hexdigest()
            service = Service(gateway=gateway_report(), github=200,
                              model_host=model_report(manifest=manifest, compose=sha))
            counts, text = run(service, session=session.replace(MODEL_SHA, sha), full=True)
            self.assertEqual((counts["failed"], counts["warned"]), (0, 0), text)
            return counts, text, text.split("summary", 1)[1].splitlines()[1].split(" — ")[1]
        plain = {"runner": "docker-compose", "docker_compose_file": MODEL_MANIFEST}
        for manifest in (MODEL_MANIFEST, json.dumps(plain),
                         json.dumps({**plain, "pre_launch_script": " \n", "init_script": [""]})):
            _, text, line = last(manifest)
            self.assertEqual(line, "\033[32mevery check that ran passed\033[0m")
            self.assertNotIn("start script", text)
        script = "echo \x1b[2J hi\n"
        _, text, line = last(json.dumps({**plain, "pre_launch_script": script}))
        self.assertEqual(line, "\033[32mevery check that ran passed\033[0m · not checked: the start script (pre_launch_script)")
        self.assertIn("start script (pre_launch_script, model list): its text is attested, not checked — read it in the "
                      "report's app_compose, field pre_launch_script "
                      f"(sha256 {hashlib.sha256(script.encode()).hexdigest()})", text)
        self.assertNotIn("\x1b[2J", text)
        _, text, line = last(json.dumps({**plain, "pre_launch_script": script, "init_script": ["a", "b"]}))
        self.assertTrue(line.endswith("the start script (init_script, pre_launch_script)"), line)
        self.assertEqual(text.count("its text is attested, not checked"), 3)
        # a file that could hide an image, and an image that is only a tag
        for compose, says in ((MODEL_MANIFEST + "  b: {image: evil}\n", "couldn't read this file safely (a service in braces)"),
                              (MODEL_MANIFEST + "  b:\n    image: evil:1 # " + "nearaidev/x@sha256:" + "ab" * 32 + "\n",
                               "evil:1: no digest in the file, so nothing to look up — not checked")):
            counts, text, line = last(json.dumps({**plain, "docker_compose_file": compose}))
            self.assertIn(says, text)
            self.assertEqual(line, "\033[33mnothing failed · 1 check(s) not run\033[0m")
            self.assertNotIn("nearaidev/x", text)

    def test_nothing_near_ai_says_reaches_the_terminal_as_a_command(self):
        # a status line's words, an action log's hash and a model's name are near.ai's text: a terminal
        # acts on an escape in them (erase a line, set the title), and the last line could be painted over
        erase = "\x1b[1A\x1b[2K\r"
        counts, text = run(Service(gateway_status=500, reason="no" + erase, model_host=model_report()))
        self.assertIn("could not fetch gateway report: HTTP Error 500: no?[1A?[2K?", text)
        log = {"actions": [{"action": "compose_up", "file": "a.yaml", "commit": "c" * 40, "file_sha256": erase + "a" * 55}]}
        counts, text = run(Service(gateway=gateway_report(), model_host={**model_report(), "event_log": log}))
        self.assertIn("the action log's hash isn't 64 hex digits, so the file isn't fetched", text)
        counts, text = run(Service(gateway=gateway_report(), model_host=model_report()),
                           session=SESSION.replace('"test/model-1"', '"test/model-1\\x1b]0;x\\x07\\u202e"'))
        self.assertIn("model test/model-1?]0;x??", text)
        for said in (text, run(Service(gateway_status=500, reason=erase, model_host=model_report(signing=erase)))[1]):
            body = said.replace("\n", "")
            for colour in ("\033[32m", "\033[31m", "\033[33m", "\033[2m", "\033[1m", "\033[0m"):
                body = body.replace(colour, "")
            self.assertNotRegex(body, "[\x00-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]")

    def test_a_manifest_with_half_a_character_is_a_failure_not_a_crash(self):
        broken = MODEL_MANIFEST + "# \ud800\n"
        counts, text = run(Service(gateway=gateway_report(), model_host=model_report(manifest=broken)))
        self.assertIn("model host: no manifest hashes to its attested compose_hash", text)

    def test_one_machine_whose_manifest_does_not_hash_is_a_failure(self):
        good, other = model_report(), model_report(manifest=MODEL_MANIFEST + "#")
        gateway = {**gateway_report(), "model_attestations": [good, other]}
        counts, text = run(Service(gateway=gateway, model_host=good))
        self.assertIn("manifests hash to no attested compose_hash", text)
        self.assertGreater(counts["failed"], 0, text)

    def test_a_changed_signing_key_still_fails_when_evidence_is_present(self):
        service = Service(gateway=gateway_report(signing="0xdead" + "0" * 35),
                          model_host=model_report())
        counts, text = run(service, api_key="key")
        self.assertGreater(counts["failed"], 0, text)
        self.assertIn("signing key changed since your session", text)

    def test_a_redeploy_with_intact_keys_warns_rather_than_fails(self):
        # New compose, new machine measurements, same sealed signing key: the
        # signature of a legitimate redeploy, not of tampering.
        redeployed = GATEWAY_MANIFEST.replace("cloud-api@sha256:" + "ab" * 32,
                                              "cloud-api@sha256:" + "ef" * 32)
        service = Service(
            gateway=gateway_report(manifest=redeployed,
                                   compose=hashlib.sha256(redeployed.encode()).hexdigest(),
                                   mrtd="ff" + "0" * 94, os_image="ff" + "0" * 62),
            model_host=model_report())
        counts, text = run(service, api_key="key")
        self.assertEqual(counts["failed"], 0, text)
        self.assertGreater(counts["warned"], 0, text)
        self.assertIn("legitimate redeploy", text)
        # the last line doesn't drop what was not run because something changed
        self.assertRegex(text.split("summary", 1)[1].splitlines()[1],
                         r"change\(s\) to re-verify — nothing failed · \d+ check\(s\) not run\x1b\[0m$")

    def test_the_last_line_names_the_start_script_whatever_else_it_says(self):
        scripted = json.dumps({"runner": "docker-compose", "docker_compose_file": MODEL_MANIFEST, "pre_launch_script": "echo hi"})
        sha = hashlib.sha256(scripted.encode()).hexdigest()
        service = Service(gateway=gateway_report(), model_host=model_report(manifest=scripted, compose=sha))
        counts, text = run(service, session=SESSION.replace(MODEL_SHA, sha))
        self.assertEqual(counts["failed"], 0, text)
        self.assertGreater(counts["unchecked"], 0, text)
        self.assertTrue(text.split("summary", 1)[1].splitlines()[1].endswith(
            "check(s) not run\033[0m · not checked: the start script (pre_launch_script)"), text)


class SelfVerifyReadsCompose(unittest.TestCase):
    """`compose_images` on spellings Docker Compose v5.8.1 starts a container from (asked 2026-12-23,
    `docker compose config`): each image Docker runs is in the list, or the file is refused."""

    def images(self, compose):
        namespace = {"__name__": "selfverify_under_test"}
        exec(compile(render(SESSION), "teemoon_verify.py", "exec"), namespace)
        try:
            return namespace["compose_images"](compose)
        except ValueError as e:
            return str(e)

    def test_a_post_quantum_key_counts_only_inside_its_hardware_report(self):
        namespace = {"__name__": "post_quantum"}
        exec(compile(render(SESSION), "teemoon_verify.py", "exec"), namespace)
        pq_key = namespace["pq_key"]
        for name in ("glm53flash", "dsv41_1214"):
            recorded = json.loads((pathlib.Path(__file__).resolve().parent.parent / "confidential/src/testFixtures/resources/fixtures/nearai-live-20270101" / f"nearai_live_{name}_post_quantum_20270101.json").read_text())
            entries, nonce = recorded["report"]["model_attestations"], recorded["nonce"]
            keys = [pq_key(e, nonce) for e in entries]
            self.assertTrue(all(keys))
            self.assertEqual(len(set(keys)), len(entries))
            self.assertTrue(all(len(k) == 130 for k in keys))
            self.assertIsNone(pq_key(entries[0], "00" * 32))
            self.assertIsNone(pq_key({**entries[0], "model_name": "another"}, nonce))
            self.assertIsNone(pq_key({**entries[0], "encryption_public_key": "07" * 1216}, nonce))
            self.assertIsNone(pq_key({}, nonce))

    def test_a_merge_written_as_a_pair_in_brackets_hides_no_image(self):
        # `<<: [image: x]` is a list of one mapping, and Docker merges it into the service
        good = "services:\n  a:\n    image: nearaidev/a@sha256:" + "ab" * 32 + "\n  b:\n"
        for merge in ("<<: [image: evil/app:1]", "<<: [ \"image\" : evil/app:1 ]", "<<: ['image':evil/app:1]",
                      "<<: [restart: always, image: evil/app:1] # merged", "<<: [*c, image: evil/app:1]"):
            read = self.images("x-c: &c\n  restart: always\n" + good + "    " + merge + "\n")
            self.assertTrue(isinstance(read, str) or "evil/app:1" in read, f"{merge}: {read}")
        # a list of words is still read: near.ai's files have them
        self.assertIsInstance(self.images(good + "    image: b\n    ports: [8000:8000]\n    command: [\"a: b\", c:d, 'x: y', --image=z]\n"), set)
        self.assertIsInstance(self.images("x-c: &c\n  restart: always\n" + good + "    image: b\n    <<: [*c]\n"), set)


    def test_an_image_built_on_the_machine_is_not_looked_up_by_a_digest(self):
        # Docker takes `build:` beside an image with a digest; what runs is then what was built
        # there, and the digest's build record would be shown for it
        digest = "nearaidev/a@sha256:" + "ab" * 32
        for build in ("build: .", "build: {context: .}", "build:\n      context: .", "\"build\": ."):
            for service in (f"    image: {digest}\n    {build}\n", f"    {build}\n    image: {digest}\n"):
                self.assertEqual(self.images("services:\n  a:\n" + service), "an image that is built here and named by a digest", service)
        # near.ai's own way stays read: a name for what is built, and the digest of what it is built from
        built = self.images("services:\n  a:\n    image: built-here:1\n    build:\n      dockerfile_inline: |\n        FROM " + digest + "\n")
        self.assertEqual(built, {"built-here:1", digest})
        self.assertEqual(self.images("services:\n  a:\n    image: " + digest + "\n  b:\n    image: c:1\n    build: .\n"), {digest, "c:1"})

    def test_a_manifest_is_strict_json_or_not_read(self):
        file = json.dumps("services:\n  a:\n    image: x:1\n")
        self.assertEqual(self.images('{"a": 1.5, "docker_compose_file": ' + file + "}"), {"x:1"})
        for odd in ('"a": NaN', '"a": 01', '"a": 1e99999', '"a": 1e-99999', '"a": -Infinity', '"a": "\t"', '"a": "\\ud800"', '"a": {"b": 1, "b": 2}', '"docker_compose_file": ""'):
            with self.subTest(odd):
                self.assertEqual(self.images("{" + odd + ', "docker_compose_file": ' + file + "}"), "its manifest is not plain JSON")
        self.assertEqual(self.images('{"docker_compose_file": ' + file + ",}"), "its manifest is not plain JSON")

    def test_an_image_behind_a_variable_has_its_own_name(self):
        # near.ai's launcher files: read with the variable's name in front, its own image was called a third party's
        image = "nearaidev/compose-manager@sha256:" + "ab" * 32
        file = "services:\n  a:\n    image: x:1\n    environment:\n      - "
        for said in ("M=${M_IMAGE:-" + image + "}", "M=${M_IMAGE:-docker.io/" + image + "}"):
            named = said.split(":-")[1][:-1]
            self.assertEqual(self.images(file + said + "\n"), {"x:1", named})


#: The Compose file names the launcher's linux/amd64 CHILD; near.ai attests the OCI INDEX that lists it. The index,
#: protects: one script in both apps, the one the iPhone's suite tests too. A change goes into both, with this value.
SHARED_SHA256 = "3f98e8bd3c44921e2dc4f0366c0a02730887ca9596c4a6d3c9c3e353a06dbe4c"
#: GitHub's answer for it and the rules' cases are the ones the app's own lookup is tested with (LauncherIndexRulesTest).
TRUST = (pathlib.Path(__file__).resolve().parent.parent / "confidential" / "src" / "test" / "resources" / "fixtures"
         / "nearai-trust")
RULES = json.loads((TRUST / "launcher-index-rules.json").read_text())
LAUNCHER_CHILD, LAUNCHER_INDEX = RULES["child"], RULES["index_digest"]
INDEX_BYTES = (TRUST / RULES["index_file"]).read_bytes()
INDEX_RECORD = (TRUST / RULES["attestation_file"]).read_bytes()
HUB = "https://registry-1.docker.io/v2/nearaidev/compose-manager-launcher"


def launcher_manifest(image="nearaidev/compose-manager-launcher"):
    return "services:\n  launcher:\n    image: " + image + "@sha256:" + LAUNCHER_CHILD + "\n"


class Reply:
    def __init__(self, status=200, body=b"", headers=None):
        self.status, self._body, self.headers = status, body, headers or {}

    def read(self):
        return self._body

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


class LauncherService(Service):
    """The report hosts as above, plus GitHub (the index's attestation, on the builder's repo only) and Docker Hub."""

    def __init__(self, tags=None, indexes=None, tag_list=(), registry_down=False, manifest=None,
                 record=INDEX_RECORD, record_status=200, index=LAUNCHER_INDEX, absent=None, others=503, link=None):
        self.link = link   # another page of the tag list, as a registry says it
        self.manifest = manifest or launcher_manifest()
        super().__init__(gateway=gateway_report(),
                         model_host=model_report(manifest=self.manifest,
                                                 compose=hashlib.sha256(self.manifest.encode()).hexdigest()))
        self.tags = tags or {}
        self.indexes = indexes or {}
        self.tag_list = list(tag_list)
        self.registry_down = registry_down
        self.record, self.record_status, self.index = record, record_status, index
        #: The headers of GitHub's 404s.
        self.absent = absent or {}
        #: GitHub's answer for every other image.
        self.others = others
        self.registry, self.github_asked = [], []
        self.index_accept = []

    def session(self):
        return SESSION.replace(MODEL_SHA, hashlib.sha256(self.manifest.encode()).hexdigest())

    def urlopen(self, req, timeout=None):
        url = req.full_url if hasattr(req, "full_url") else str(req)
        if url.startswith("https://api.github.com/"):
            self.github_asked.append(url)
            if url.endswith(f"/repos/nearai/compose-manager/attestations/sha256:{self.index}") and self.record_status != 404:
                if self.record_status != 200:
                    raise urllib.error.HTTPError(url, self.record_status, "unavailable", {}, None)
                return Reply(200, self.record)
            if LAUNCHER_CHILD in url or self.index in url:
                raise urllib.error.HTTPError(url, 404, "Not Found", self.absent, None)
            if self.others == 200:
                return Reply(200, b"{}")
            raise urllib.error.HTTPError(url, 503, "unavailable", {}, None)
        if "docker.io" in url:
            self.registry.append((req.get_method(), url))
            if self.registry_down:
                raise urllib.error.HTTPError(url, 503, "unavailable", {}, None)
            if url.startswith("https://auth.docker.io/token"):
                return Reply(200, b'{"token": "t0k"}')
            ref = url.rsplit("/", 1)[1]
            if url.endswith("/tags/list"):
                return Reply(200, json.dumps({"tags": self.tag_list}).encode(), headers={"Link": self.link} if self.link else {})
            if ref.startswith("sha256:"):
                self.index_accept.append(req.get_header("Accept"))
                body = self.indexes.get(ref[7:])
                if body is None:
                    raise urllib.error.HTTPError(url, 404, "absent", {}, None)
                return Reply(200, body)
            if ref not in self.tags:
                raise urllib.error.HTTPError(url, 404, "absent", {}, None)
            return Reply(200, headers={"Docker-Content-Digest": "sha256:" + self.tags[ref]})
        return super().urlopen(req, timeout)


def signed_by(identity, ref, digest=LAUNCHER_INDEX):
    """GitHub's answer for the index, its certificate and its statement naming another build."""
    answer = json.loads(INDEX_RECORD)
    bundle = answer["attestations"][0]["bundle"]
    certificate = bundle["verificationMaterial"]["certificate"]
    der = base64.b64decode(certificate["rawBytes"])
    was = RULES["rule_a_signer"]["workflow_identity"].encode()
    n, m = len(identity), len(was)
    old = bytes([4, m + 4, 48, m + 2, 134, m]) + was
    assert old in der
    certificate["rawBytes"] = base64.b64encode(der.replace(old, bytes([4, n + 4, 48, n + 2, 134, n]) + identity.encode())).decode()
    statement = json.loads(base64.b64decode(bundle["dsseEnvelope"]["payload"]))
    statement["subject"][0]["digest"]["sha256"] = digest
    statement["predicate"]["buildDefinition"]["externalParameters"]["workflow"]["ref"] = ref
    bundle["dsseEnvelope"]["payload"] = base64.b64encode(json.dumps(statement).encode()).decode()
    return json.dumps(answer).encode()


def transformed(how):
    """The index's bytes as the rules file changes them (LauncherIndexRulesTest.transformed)."""
    if how == "none":
        return INDEX_BYTES
    if how == "append_space":
        return INDEX_BYTES + b" "
    index = json.loads(INDEX_BYTES)
    child = next(m for m in index["manifests"] if m["digest"] == "sha256:" + LAUNCHER_CHILD)
    if how == "child_platform_arm64":
        child["platform"]["architecture"] = "arm64"
    elif how == "child_as_attestation_manifest":
        child["annotations"] = {"vnd.docker.reference.type": "attestation-manifest"}
    elif how == "child_digest_last_hex_to_0":
        child["digest"] = child["digest"][:-1] + "0"
    else:
        raise AssertionError(how)
    return json.dumps(index).encode()


class SelfVerifyLauncherIndex(unittest.TestCase):
    """The script looks the launcher up through its index, as the app does (ProvenanceService.resolveIndex)."""

    CHILD = f"compose-manager-launcher@{LAUNCHER_CHILD[:12]}…"
    OK = (f"{CHILD} is the linux/amd64 image in index "
          f"{LAUNCHER_INDEX[:12]}…, which has a build attestation on nearai/compose-manager (build.yml on master)")
    BAD = f"{CHILD} has NO build attestation, and no index near.ai published lists it"
    SKIP = f"{CHILD}: Docker Hub unavailable — no evidence either way"

    def line(self, service):
        """(the mark, the text) of the one line about the launcher."""
        counts, text = run(service, api_key="key", session=service.session())
        lines = [line for line in text.splitlines() if "compose-manager-launcher" in line]
        self.assertEqual(len(lines), 1, text)
        said = lines[0].replace("\033[0m", "").strip()
        for colour in ("\033[32m", "\033[31m", "\033[2m"):
            said = said.replace(colour, "")
        self.assertEqual(counts["failed"], said.startswith("✗"), text)
        return said[0], said[2:], text

    def found(self, **more):
        return LauncherService(**{"tags": {"prod": LAUNCHER_INDEX}, "indexes": {LAUNCHER_INDEX: INDEX_BYTES}, **more})

    def test_the_child_verifies_through_the_index_on_a_later_tag(self):
        service = LauncherService(tags={"v2": LAUNCHER_INDEX}, indexes={LAUNCHER_INDEX: INDEX_BYTES},
                                  tag_list=["v1", "prod", "v2"])
        mark, said, text = self.line(service)
        self.assertEqual((mark, said), ("✓", self.OK), text)
        heads = [u.rsplit("/", 1)[1] for m, u in service.registry if m == "HEAD"]
        self.assertEqual(heads, ["prod", "latest", "v2"], "prod, latest, then newest-first")
        self.assertIn(("GET", f"{HUB}/manifests/sha256:{LAUNCHER_INDEX}"), service.registry, "the index is read by digest")
        self.assertEqual(service.index_accept, ["application/vnd.oci.image.index.v1+json"])

    def test_bytes_that_do_not_hash_to_the_digest_list_nothing(self):
        mark, said, text = self.line(self.found(indexes={LAUNCHER_INDEX: INDEX_BYTES + b" "}))
        self.assertEqual((mark, said), ("✗", self.BAD), text)

    def test_no_index_lists_the_child(self):
        mark, said, text = self.line(LauncherService(tag_list=["v1"]))
        self.assertEqual((mark, said), ("✗", self.BAD), text)

    def test_docker_hub_down_is_no_evidence_either_way(self):
        mark, said, text = self.line(LauncherService(registry_down=True))
        self.assertEqual((mark, said), ("−", self.SKIP), text)
        self.assertIn("re-run later", text.split("summary", 1)[1])
        self.assertNotIn("NO build attestation", text)

    # ---- the app's own rules, from the file its lookup is tested with

    def test_the_rules_the_app_is_held_to(self):
        marks = {"verified": "✓", "refused": "✗", "unpublished": "✗"}
        for case in RULES["rule_a_signer"]["cases"]:
            service = self.found(record=signed_by(case["workflow_identity"], case["source_ref"]))
            mark, said, text = self.line(service)
            self.assertEqual(mark, marks[case["expect"]], case["name"])
            if mark == "✗":
                self.assertEqual(said, f"{self.CHILD} is the linux/amd64 image in index {LAUNCHER_INDEX[:12]}…, but the build "
                                       "attestation nearai/compose-manager has for that index isn't from its build.yml on master")
        for case in RULES["rule_b_child_linux_amd64"]["cases"]:
            body = transformed(case["transform"])
            digest = hashlib.sha256(body).hexdigest()
            record = signed_by(RULES["rule_a_signer"]["workflow_identity"], "refs/heads/master", digest)
            mark, _, text = self.line(LauncherService(tags={"prod": digest}, indexes={digest: body}, record=record, index=digest))
            self.assertEqual(mark, marks[case["expect"]], case["name"] + text)
        for case in RULES["rule_c_bytes_hash"]["cases"]:
            mark, _, text = self.line(self.found(indexes={LAUNCHER_INDEX: transformed(case["transform"])}))
            self.assertEqual(mark, marks[case["expect"]], case["name"])

    def test_githubs_yes_alone_is_not_the_builders_attestation(self):
        master = RULES["rule_a_signer"]["workflow_identity"]
        for record in (b'{"attestations": []}', b"{}", b"", b"[]", b"\xff", b"[" * 100000, b'{"attestations": [{"bundle": 1}]}',
                       signed_by(master, "refs/heads/dev"), signed_by(master, "refs/heads/master", LAUNCHER_CHILD),
                       signed_by(master + "2", "refs/heads/master")):
            mark, said, text = self.line(self.found(record=record))
            self.assertEqual(mark, "✗", record[:60])
            self.assertIn("isn't from its build.yml on master", said)

    def test_an_index_without_an_attestation_and_github_not_answering(self):
        mark, said, _ = self.line(self.found(record_status=404))
        self.assertEqual((mark, said), ("✗", f"{self.CHILD} is the linux/amd64 image in index {LAUNCHER_INDEX[:12]}…, which has "
                                             "NO build attestation on nearai/compose-manager or nearai/cvm-compose-files"))
        for status in (403, 429, 503):
            mark, said, text = self.line(self.found(record_status=status))
            self.assertEqual(mark, "−", text)
            self.assertIn(f"GitHub attestations API unavailable (HTTP {status}", said)

    def test_a_404_with_no_requests_left_is_no_answer(self):
        # GitHub answers 404 for what exists once the hour's requests are used up; the app takes that for no answer
        service = self.found(absent={"x-ratelimit-remaining": "0"})
        mark, said, text = self.line(service)
        self.assertEqual(mark, "−", text)
        self.assertIn("no evidence either way", said)
        self.assertEqual(service.registry, [])
        self.assertEqual(self.line(self.found(absent={"x-ratelimit-remaining": "9"}))[0], "✓")

    def test_only_the_launchers_own_repository_is_looked_up(self):
        for image in ("docker.io/nearaidev/compose-manager-launcher", "index.docker.io/nearaidev/compose-manager-launcher",
                      "nearaidev/compose-manager-launcher:prod"):
            self.assertEqual(self.line(self.found(manifest=launcher_manifest(image)))[0], "✓", image)
        for image in ("ghcr.io/nearaidev/compose-manager-launcher", "nearai/compose-manager-launcher",
                      "nearaidev/x/compose-manager-launcher", "localhost:5000/nearaidev/compose-manager-launcher"):
            service = self.found(manifest=launcher_manifest(image))
            mark, said, _ = self.line(service)
            self.assertEqual(mark, "✗", image)
            self.assertIn("has NO build attestation on nearai/compose-manager or", said)
            self.assertEqual(service.registry, [], image)

    def test_what_docker_hub_says_chooses_no_address_and_reaches_no_terminal(self):
        # the tags and the index are near.ai's own text
        service = self.found(tags={}, tag_list=["../../../evil", "a?b", "a#b", "a b", "x\x1b[2J", "é", "", 7, None, "ok"])
        mark, said, text = self.line(service)
        self.assertEqual((mark, said), ("−", self.SKIP), text)
        self.assertEqual({u for _, u in service.registry if not u.startswith("https://auth.docker.io/token?")},
                         {f"{HUB}/manifests/prod", f"{HUB}/manifests/latest", f"{HUB}/tags/list", f"{HUB}/manifests/ok"})
        for digest in ("../../evil", LAUNCHER_INDEX + "/../x", LAUNCHER_INDEX[:-1], ""):
            service = self.found(tags={"prod": digest})
            mark, said, text = self.line(service)
            self.assertEqual((mark, said), ("−", self.SKIP), text)
            self.assertFalse([u for _, u in service.registry if "sha256:" in u], digest)

    def test_an_index_in_a_strange_shape_lists_nothing(self):
        listed = {"digest": "sha256:" + LAUNCHER_CHILD, "platform": {"os": "linux", "architecture": "amd64"}}
        media = {"mediaType": "application/vnd.oci.image.index.v1+json"}
        for index in ([], 1, None, media, {**media, "manifests": 5}, {**media, "manifests": {"a": listed}}, {**media, "manifests": [1, None, []]},
                      {**media, "manifests": [{**listed, "platform": "linux"}]}, {"manifests": [listed]},
                      {"mediaType": "application/vnd.docker.distribution.manifest.list.v2+json", "manifests": [listed]}, b"[" * 100000, b"\xff\xfe"):
            body = index if isinstance(index, bytes) else json.dumps(index).encode()
            digest = hashlib.sha256(body).hexdigest()
            mark, said, text = self.line(LauncherService(tags={"prod": digest}, indexes={digest: body}))
            self.assertEqual((mark, said), ("✗", self.BAD), body[:80])

    def test_the_search_ends(self):
        # the app's ceiling, and no wait of an hour on a registry that stopped answering
        tags = [f"staging-2026{n:04}" for n in range(1, 251)]
        for tag, expect in (("staging-20260051", "✓"), ("staging-20260050", "−")):
            service = LauncherService(tags={tag: LAUNCHER_INDEX}, indexes={LAUNCHER_INDEX: INDEX_BYTES}, tag_list=tags)
            self.assertEqual(self.line(service)[0], expect, tag)
            self.assertEqual(len([m for m, _ in service.registry if m == "HEAD"]), 202)
        service = LauncherService(tags={t: "x" for t in tags}, tag_list=tags)
        self.assertEqual(self.line(service)[0], "−")
        self.assertLess(len(service.registry), 10)

    def test_a_list_that_goes_on_proves_no_absence(self):
        # past the ceiling, or on another page, the launcher's own tag may stand: no failure is said of a build that may be attested
        part = f"{self.CHILD}: more launcher tags on Docker Hub than were looked at — no evidence either way"
        tags = [f"staging-2026{n:04}" for n in range(1, 202)]
        for service, expect in ((LauncherService(tag_list=tags), ("−", part)), (LauncherService(tag_list=tags[:200] + ["prod", "latest"]), ("✗", self.BAD)),
                                (LauncherService(tag_list=["v1"], link='</v2/x/tags/list?last=v1&n=1>; rel="next"'), ("−", part))):
            mark, said, text = self.line(service)
            self.assertEqual((mark, said), expect, text)

    def test_the_only_header_of_the_kind_is_docker_hubs_own_visitor_token(self):
        service = self.found()
        run(service, api_key=KEY, session=service.session())
        self.assertTrue(service.registry)
        self.assertEqual(service.keyed, [], "a report host or GitHub was sent a key")


class SelfVerifyContract(unittest.TestCase):

    def test_the_script_is_the_one_the_iphone_ships(self):
        self.assertEqual(hashlib.sha256(render().encode()).hexdigest(), SHARED_SHA256)

    def test_every_session_field_is_actually_checked(self):
        """A value shown under SESSION is a value the reader is told was
        verified. `mrtd` and `os_image_hash` were embedded, printed and never
        compared against anything until 2026-08-23."""
        script = render()
        head, rest = script.split("SESSION = {", 1)
        block, body = rest.split("\n}\n", 1)
        fields = [line.split('"')[1] for line in block.splitlines()
                  if line.strip().startswith('"')]
        self.assertGreater(len(fields), 5)
        # "Read" means the name appears in the body at all — the checks index
        # SESSION directly in some places and loop over field names in others
        # (`for field, what in (("mrtd", …), …)`), and a contract test that
        # insisted on one spelling would have passed the very bug it is here
        # to catch.
        unused = [f for f in fields
                  if f'"{f}"' not in body and f"'{f}'" not in body]
        self.assertEqual(unused, [],
                         f"embedded under SESSION but never read: {unused}")


    def test_python_3_9_reads_it(self):
        ast.parse(render(), feature_version=(3, 9))


LIVE = (pathlib.Path(__file__).resolve().parent.parent / "confidential" / "src" / "testFixtures" / "resources" / "fixtures"
        / "nearai-live-20261222" / "answers.json.gz")
KEY = "sk-the-persons-own-key"


def recorded(number):
    """One of near.ai's recorded answers, whole, and the nonce it echoes."""
    root = json.loads(gzip.decompress(LIVE.read_bytes()))
    def whole(e):
        if isinstance(e, dict):
            return whole(root["shared"][e["$shared"]]) if set(e) == {"$shared"} else {k: whole(v) for k, v in e.items()}
        return [whole(x) for x in e] if isinstance(e, list) else e
    answer = root["answers"][number]
    return whole(answer["body"]), answer["query"].split("nonce=")[1].split("&")[0]


def recorded_session(gateway, node, **more):
    return "SESSION = " + repr({
        "captured_at": "2026-12-22T06:09:00Z", "model": "z-ai/glm-5.3-flash",
        "gateway_base": "https://gateway.example/v1", "direct_base": "https://model.example/v1",
        "gateway_signing_address": gateway["signing_address"], "gpu_signing_address": node["signing_address"],
        "compose_hash": gateway["info"]["compose_hash"], "gpu_node_compose_hash": node["info"]["compose_hash"],
        "model_ed25519_pubkey": node["signing_public_key"], "mrtd": gateway["info"]["tcb_info"]["mrtd"],
        "model_pq_key":            None,
        "os_image_hash": gateway["info"]["os_image_hash"], **more}) + "\n"


class SelfVerifyRecordedIntelMachine(unittest.TestCase):
    """DeepSeek V4.1 Flash 1017 on 2026-12-22: an Intel machine whose launcher is attested through the published index alone
    (GLM 5.3 Flash's name a newer launcher, which has a record of its own)."""

    def test_it_ends_without_a_failure_so_full_goes_on(self):
        # GitHub's answers for the other images were not recorded: this takes it that each has a record
        gateway, node = recorded("05")[0]["gateway_attestation"], recorded("23")[0]
        service = LauncherService(tags={"v2": LAUNCHER_INDEX}, tag_list=["v1", "v2"], indexes={LAUNCHER_INDEX: INDEX_BYTES}, others=200)
        service.gateway, service.model_host, service.ed25519 = gateway, node, node["signing_public_key"]
        counts, text = run(service, session=recorded_session(gateway, node, model=node["model_name"]), full=True)
        self.assertEqual(counts["failed"], 0, text)
        self.assertIn(SelfVerifyLauncherIndex.OK, text)
        images = [line for line in text.splitlines() if "has a build attestation on" in line]
        self.assertGreaterEqual(len(images), 5, text)
        self.assertNotRegex(text, r"nearai[^ ]*…: third-party|compose-manager[^ ]*…: third-party|IMAGE:")


class SelfVerifyOverTheWire(unittest.TestCase):
    """GLM 5.3 Flash as near.ai answered for it on 2026-12-22, asked without a key: the gateway's list of
    machines, the direct host, and the gateway's own report (the same `gateway_attestation`, alone)."""

    @classmethod
    def setUpClass(cls):
        cls.listed, cls.list_nonce = recorded("06")
        cls.node, cls.node_nonce = recorded("22")

    def play(self, *, statuses=None, full=False):
        """Runs the file. Returns (exit code, what it printed, what the server was asked, what near.ai's verifiers were given)."""
        asked, statuses = [], statuses or {}
        own = {"gateway_attestation": self.listed["gateway_attestation"]}

        class Handler(http.server.BaseHTTPRequestHandler):
            def answer(handler):
                asked.append((handler.command, handler.path, str(handler.headers)))
                route = ("node" if handler.path.startswith("/node/") else "" if not handler.path.startswith("/gateway/")
                         else "list" if "&model=" in handler.path else "gateway")
                status = statuses.get(route, 200) if route else 503
                body = b"{}"
                if status == 200:
                    answer, nonce = {"node": (self.node, self.node_nonce), "list": (self.listed, self.list_nonce),
                                     "gateway": (own, self.list_nonce)}[route]
                    body = json.dumps(answer).replace(nonce, handler.path.split("nonce=")[1].split("&")[0]).encode()
                handler.send_response(status)
                handler.send_header("content-length", str(len(body)))
                handler.end_headers()
                handler.wfile.write(body)
            do_GET = do_CONNECT = do_POST = answer

            def log_message(handler, *args):
                pass

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        here = f"http://127.0.0.1:{server.server_address[1]}"
        gateway, node = self.listed["gateway_attestation"], self.node
        session = recorded_session(gateway, node, gateway_base=here + "/gateway/v1", direct_base=here + "/node/v1")
        with tempfile.TemporaryDirectory() as folder:
            folder = pathlib.Path(folder)
            (folder / "teemoon_verify.py").write_text(render(session))
            (folder / "cryptography.py").write_text("raise ImportError\n")  # section 5 opens port 443
            # near.ai's verifier, as a stand-in that says what it was given
            (folder / "bin").mkdir()
            verifier = ('import os, sys; print("GIVEN", os.path.basename(sys.argv[0]), '
                        'os.environ.get("API_KEY"), os.environ.get("NEARAI_CLOUD_API_KEY"))')
            git = folder / "bin" / "git"
            # pip, as a stand-in that says what it was told to install
            (folder / "pip").mkdir()
            (folder / "pip" / "__init__.py").write_text("")
            (folder / "pip" / "__main__.py").write_text("import os, sys; open(os.environ['GIVEN_TO_PIP'], 'w').write(' '.join(sys.argv[1:]))\n")
            # external: Debian's Python has no ensurepip, so `-m venv` fails there; this stand-in links the running Python
            (folder / "venv").mkdir()
            (folder / "venv" / "__init__.py").write_text("")
            (folder / "venv" / "__main__.py").write_text("import os, sys; at = os.path.join(sys.argv[1], 'bin'); os.makedirs(at)\n"
                                                         "os.symlink(sys.executable, os.path.join(at, 'python3'))\n")
            git.write_text("#!/bin/sh\necho \"$@\" >> \"$GIVEN_TO_GIT.said\"\n[ \"$1\" = init ] || exit 0\nfor repo; do :; done\nmkdir -p \"$repo/py\"\n"
                           "echo \"${API_KEY}${NEARAI_CLOUD_API_KEY}\" > \"$GIVEN_TO_GIT\"\n"
                           "for v in model tls chat encrypted_chat; do echo '" + verifier + "' > \"$repo/py/${v}_verifier.py\"; done\n")
            git.chmod(0o755)
            env = {k: v for k, v in os.environ.items() if not k.lower().endswith("_proxy")}
            env.update(NEARAI_CLOUD_API_KEY=KEY, API_KEY="sk-of-something-else", https_proxy=here, http_proxy=here, no_proxy="127.0.0.1",
                       PYTHONPATH=str(folder), PATH=f"{folder / 'bin'}{os.pathsep}{env['PATH']}", TMPDIR=str(folder),
                       GIVEN_TO_GIT=str(folder / "git-was-given"), GIVEN_TO_PIP=str(folder / "pip-was-given"))
            done = subprocess.run([sys.executable, "teemoon_verify.py"] + ["--full"] * full, cwd=folder, env=env,
                                  stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=100)
            server.shutdown()
            server.server_close()
            self.assertEqual(done.stderr, "")
            if full:
                self.assertEqual((folder / "git-was-given").read_text().strip(), "", "git was handed a key")
                self.fetched = (folder / "git-was-given.said").read_text().splitlines()
                self.installed = (folder / "pip-was-given").read_text().split()
        given = [line.split()[1:] for line in done.stdout.splitlines() if line.startswith("GIVEN")]
        return done.returncode, done.stdout, asked, given

    def no_key_went_out(self, asked):
        self.assertTrue(asked)
        for method, path, headers in asked:
            self.assertNotIn("sk-", path + headers, path)
            self.assertNotIn("authorization", headers.lower(), path)

    def test_no_key_on_the_wire_and_the_gateway_is_still_checked(self):
        code, text, asked, _ = self.play()
        self.no_key_went_out(asked)
        self.assertEqual(code, 0, text)
        reports = [path for method, path, _ in asked if method == "GET"]
        self.assertEqual([p.split("?")[0] for p in reports], ["/gateway/v1/attestation/report"] * 2 + ["/node/v1/attestation/report"] * 2)
        # the app's own question to the gateway: no model, with its certificate's fingerprint
        self.assertRegex(reports[0], r"\?signing_algo=ecdsa&nonce=[0-9a-f]{64}&include_tls_fingerprint=true$")
        for line in ("gateway signing key is the one your session verified", "gateway runs the same code identity",
                     "gateway TDX measurement (MRTD) is the one", "guest OS image the gateway reports is the one",
                     "gpu node signing key is the one", "model's E2EE public key is the one",
                     "model list: manifest hashes to its attested compose_hash",
                     "start script (pre_launch_script, model list and model host): its text is attested, not checked"):
            self.assertIn(line, text)
        # near.ai's own files are read, not refused
        self.assertNotIn("couldn't read this file safely", text)
        self.assertIn("compose-manager-launcher@", text)

    def test_a_401_on_the_wire_is_not_checked(self):
        code, text, asked, _ = self.play(statuses={"gateway": 401, "list": 403})
        self.no_key_went_out(asked)
        self.assertEqual(code, 0, text)
        self.assertIn("near.ai refused the gateway report without a key (HTTP 401) — not checked", text)
        self.assertIn("near.ai refused the model list report without a key (HTTP 403) — not checked", text)
        self.assertIn("gateway signing key not checked", text)
        self.assertNotIn("gateway signing key is the one", text)
        self.assertNotIn("\033[31m✗", text)

    def test_full_hands_the_key_to_the_chat_checks_only(self):
        _, text, asked, given = self.play(full=True)
        self.no_key_went_out(asked)
        self.assertEqual(given, [["model_verifier.py", "None", "None"], ["tls_verifier.py", "None", "None"],
                                 ["chat_verifier.py", KEY, "None"], ["encrypted_chat_verifier.py", KEY, "None"]], text)

    def test_full_runs_one_commit_and_the_exact_packages(self):
        # protects: what is handed the person's key can't change under the script (2026-12-24): near.ai's repository at a commit, not its
        # head, and each package at one version, with nothing pip may add.
        _, text, _, _ = self.play(full=True)
        commit = "fc7c2692eba814044027f5b612f24dd4ededf1e3"
        self.assertEqual([line.split()[2 if line.startswith("-C") else 0] for line in self.fetched], ["init", "fetch", "checkout"])
        self.assertTrue(self.fetched[1].endswith(" https://github.com/nearai/nearai-cloud-verifier " + commit), self.fetched)
        self.assertTrue(self.fetched[2].endswith(" " + commit), self.fetched)
        self.assertEqual(self.installed[:5], ["install", "-q", "--no-deps", "--only-binary", ":all:"])
        self.assertGreater(len(self.installed), 30)
        for package in self.installed[5:]:
            self.assertRegex(package, r"^[a-z0-9-]+==[0-9]+(\.[0-9]+)+$")
        self.assertIn("fc7c269", text)

    def test_the_line_that_asks_for_the_key_says_what_runs_with_it(self):
        asks = render().split("NEED_KEY = ", 1)[1].split("NEED_FULL", 1)[0]
        self.assertIn("the python packages installed for it run with your key", asks)

    def test_full_keeps_the_key_when_a_check_failed(self):
        # the app gives near.ai the key only once its attestation has verified; the script too
        code, text, asked, given = self.play(full=True, statuses={"node": 500})
        self.no_key_went_out(asked)
        self.assertEqual(code, 1, text)
        self.assertIn("could not fetch model host report", text)
        self.assertEqual(given, [["model_verifier.py", "None", "None"], ["tls_verifier.py", "None", "None"]], text)
        self.assertIn("chat + E2EE signature verification not run — a check above failed, so your key was not "
                      "handed to near.ai's verifiers", text)
        self.assertNotIn("NEARAI_CLOUD_API_KEY", text.split("summary", 1)[1])


if __name__ == "__main__":
    unittest.main()
