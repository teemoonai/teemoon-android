# security

## supported versions

Security fixes are made against the `main` branch and the latest build on Google Play /
the latest GitHub release. Older builds and forks are not supported — update first, then
report.

## reporting a vulnerability

Please don't open a public issue. Use GitHub's private vulnerability reporting:

[github.com/teemoonai/teemoon-android/security/advisories/new](https://github.com/teemoonai/teemoon-android/security/advisories/new)

This is the only reporting channel — not email. It keeps the report, the fix, and the
disclosure timeline in one place instead of scattered across an inbox.

We'll acknowledge a new report within **72 hours** and follow up with either a fix or a
concrete remediation plan within **30 days**. This is a small team, so those are the
promises we can actually keep, not the fastest ones we could claim.

## scope

The interesting attack surface here is the attestation and verification chain, not the
UI chrome (the full account of what the app verifies, and what it does not prove, is the
iOS repo's [`ATTESTATION.md`](https://github.com/teemoonai/teemoon-ios/blob/main/ATTESTATION.md);
known limits found since are in [`CHANGELOG.md`](CHANGELOG.md), and where Android differs, [`docs/ANDROID_NATIVE.md`](docs/ANDROID_NATIVE.md)):

- TDX quote parsing and structural validation (`confidential/TdxQuote.kt`)
- DCAP cryptographic verification (`confidential/DcapService.kt`, `dcap-qvl-android`)
- Sigstore/Rekor provenance checks on the enclave image (`confidential/ProvenanceVerifier.kt`)
- NVIDIA Remote Attestation Service (NRAS) handling of GPU evidence (`confidential/NrasService.kt`)
- E2EE: near.ai's v4 envelope, the X25519/XChaCha20-Poly1305 seal of the whole request and the
  reply opener (`confidential/E2EEV4.kt`, `confidential/E2EE.kt`), the binding of the
  encryption key to the model quote's `report_data`, and the separate binding of the
  response-signing address to the gateway/GPU quote (`confidential/TeeSignature.kt`)
- the pin of near.ai's gateway: its TLS key bound by its quote, and the pinned connection the
  sealed requests use (`confidential/GatewayTLS.kt`); the requests that carry the key outside
  the pin are listed in [`CHANGELOG.md`](CHANGELOG.md)
- the cleartext gate: nothing public is ever reached over plain HTTP
  (`providers/TeemoonHttp.kt`, `providers/Provider.kt`)
- the gateway pin and its known limit: nine requests carry the near.ai API key to near.ai
  hosts outside the pin, under the system's certificate checks alone; they are listed in
  [`docs/ANDROID_NATIVE.md`](docs/ANDROID_NATIVE.md) under "What the gateway pin does not cover"

Also in scope, and treated with the same severity as a code vulnerability: **the UI
claiming more than the code actually verifies.** A trust tier or a checkmark that
overstates what was checked is a security bug in this project, not a copy nit — that's
the audit philosophy the trust sheet exists to uphold, and a false claim there is worse
than an honest "unverified."

Out of scope:

- Attacks that require a rooted or otherwise compromised device
- near.ai's provider-side infrastructure — this repo is the client; the enclave and
  the service around it aren't ours to fix or to receive reports for
- Issues in third-party dependencies with no teemoon-specific impact (report upstream)

## what to include

Steps to reproduce, the affected file/function if you've narrowed it down, and what you'd
expect the app to do instead. For attestation or E2EE issues, note which "place" (on-device,
near.ai, home, custom) you were testing against.
