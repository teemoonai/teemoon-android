# building teemoon for Android

the short version is in the [README](../README.md#building-and-testing).

## tests on a device

```
tools/device.sh ChatJourneysTest # the user journeys on a device
```

## tests that call real providers

tests that call the real model providers (near.ai, OpenRouter and the rest, with your own keys, a few cents a run) are opt-in; see [`tools/live_cloud_suite.sh`](../tools/live_cloud_suite.sh).

## where the code comes from

[`ports.json`](../ports.json) names the Swift file each Kotlin file follows. most also name the teemoon-ios release tag whose source matches it byte for byte. where a file follows a later iOS change, it names a teemoon-ios development commit instead; that history is private, so those references can't be checked against the public repo. the audit doesn't rely on them: each release's audit page names the tagged commit of this repository that it reviewed.
