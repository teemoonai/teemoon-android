# Fixtures of the Swift and Kotlin SDKs

Used where `test-fixtures/` has no case. The generated ones hold test keys only, or keys that were not kept:

- `derived/provenance/`, `derived/sigstore/`, `derived/sigstore-timestamps/`: written by Go tests
  (`TestCrossCheckGenerateProvenance`, `...Sigstore`, `...Timestamps`) that ask `sigstore-go` about each bundle.
  `near-ai-golden-measurements.bundle.json` is NEAR AI's own public attestation, unmodified.
- `derived/sigstore-updates/`: histories of a TUF repository, written by `TestGenerateUpdateCases` and `TestGenerateKeeperCases`.
  Two answers of `withdrawn-and-the-built-in-one-older` were changed by hand since: there is no root then, not the older built-in one.
- `derived/nvidia-nras/`, `derived/intel-pcs/`, `derived/intel-revoked/`: written by three Python scripts
  (`make-nvidia-fixtures.py`, `make-intel-pcs-fixtures.py`, `make-intel-revoked-fixtures.py`).
- `cases/`, `bindings/`, `vectors/`: inputs and the answers expected, checked against the Go SDK and its libraries.
- `recorded/`, `sigstore-root-signing/`: replies of public services.

The generators are not part of this folder.
