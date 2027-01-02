<p align="center">
  <img src="assets/icon.png" alt="teemoon" width="96" />
</p>

<h1 align="center">teemoon for Android</h1>

<p align="center"><strong>private AI chat, your key.</strong></p>

<p align="center">
  <a href="https://play.google.com/store/apps/details?id=ai.teemoon">Google Play</a> · <a href="https://github.com/teemoonai/teemoon-android/releases/latest">apk</a> · <a href="https://teemoon.ai">teemoon.ai</a> · <a href="CHANGELOG.md">changelog</a> · <a href="https://github.com/teemoonai/audits/tree/main/client/teemoon-android">audit</a> · <a href="https://github.com/teemoonai/inference-sdk">SDK</a> · <a href="https://github.com/teemoonai/teemoon-ios">iOS</a>
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-AGPL--3.0-666666?labelColor=333333" alt="AGPL-3.0 license" /></a>
  <a href="https://github.com/teemoonai/teemoon-android/releases/latest"><img src="https://img.shields.io/github/v/release/teemoonai/teemoon-android?label=release&labelColor=333333&color=666666" alt="latest release" /></a>
  <a href="https://github.com/teemoonai/audits/tree/main/client/teemoon-android"><img src="https://img.shields.io/badge/audit-published-666666?labelColor=333333" alt="audits of each release" /></a>
  <a href="docs/REPRODUCIBLE.md"><img src="https://img.shields.io/badge/build-reproducible-666666?labelColor=333333" alt="reproducible builds" /></a>
  <img src="https://img.shields.io/badge/Android-14%2B%2C%2064--bit-666666?labelColor=333333" alt="Android 14 or later, 64-bit" />
</p>

teemoon is a chat app for AI models. your phone talks directly to the model you pick: on the phone, on a computer you own, or in a cloud with your own key. there is no account and no teemoon server. your chat history stays on your phone.

for near.ai, teemoon runs on our Kotlin SDK. it's public, in [our fork of near.ai's inference sdk](https://github.com/teemoonai/inference-sdk), with a Swift version for iPhone, under near.ai's MIT license. other apps can use it too.

<p align="center">
  <img src="assets/readme-private-120.png" width="24%" alt="The “who can read this?” sheet for a chat on glm-5.3-flash on near.ai: an orange shield, “encrypted to glm-5.3-flash”, a note that a review of this exact build found FLUX images kept on the server's disk, the near.ai incident card for 6–8 November, and the start of the everyday proof: your message, sealed to glm-5.3-flash's enclave key using near.ai's encryption (v4).">
  <img src="assets/readme-models-120.png" width="24%" alt="The browse models sheet listing Anthropic models, each with its input and output price and context length.">
  <img src="assets/readme-themes-120.png" width="24%" alt="A chat in the mochi light theme, end-to-end encrypted on glm-5.3-flash, asking which is less sweet, a honeycrisp or a granny smith, with the theme characters above the composer.">
  <img src="assets/readme-background-120.png" width="24%" alt="A lock screen with the notification “your answer is ready”.">
</p>

## install

**[get it on Google Play](https://play.google.com/store/apps/details?id=ai.teemoon).** needs Android 14 or later, 64-bit. older phones stay on 1.2.1.

without Google Play, for example on GrapheneOS, download the APK from [releases](https://github.com/teemoonai/teemoon-android/releases/latest) or [teemoon.ai](https://teemoon.ai), or add it to [Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/teemoonai/teemoon-android). the APK has no Google Play libraries. it's signed with the same key as the Play version, so either one can update the other:

```
8A:20:9E:D1:B6:94:AA:B9:B4:8E:1F:C2:10:C0:79:FB:12:44:C1:63:D5:8D:BB:9C:50:58:A8:E0:64:B7:4C:A8
```

every APK is rebuilt from its tag and compared with the published file. the result is in the release notes, and you can [check it yourself](docs/REPRODUCIBLE.md). what changed in each version is in the [changelog](CHANGELOG.md).

## where the model runs

| where | what you can use | your messages |
|---|---|---|
| **this phone** | Gemma 4, offline, no key | stay on the phone, unless you use web search |
| **your computer** | ollama, LM Studio, llama.cpp | go to your computer |
| **near.ai enclaves** | the models near.ai runs in its own enclaves | are encrypted to an enclave your phone checks first |
| **other clouds** | Anthropic, Grok, Fireworks, OpenRouter, NVIDIA, Brave Answers, near.ai's other models and compatible providers | go over ordinary TLS, and the provider can read them |

web search is optional. its queries go to Brave.

for Gemma 4, teemoon picks the NPU, GPU or CPU on your phone: [speeds and supported chips](docs/ON_DEVICE.md).

## features

- **photos.** take, pick or paste up to 10 per message. each is decoded in an isolated process with no permissions (JPEG, PNG, GIF and BMP by the memory-safe Wuffs, WebP by Android's own decoder). location and camera details are removed. [how it works](docs/IMAGE_DECODER.md)
- **web search.** uses your own Brave key and shows its sources.
- **background replies.** a long reply keeps going when you leave the app. a notification says when it's ready, never what it says.
- **chat search.** searches your own chats, offline.
- **quick key setup.** paste any text, such as a whole `.env` file, and teemoon finds the keys in it.
- **import from near.ai.** brings in your near.ai Private Chat export.
- **developer mode.** shows each request as it was sent.
- **7 themes,** light and dark.

## privacy and security

- **end-to-end encryption:** [architecture](https://teemoon.ai/architecture). before you send to a near.ai enclave model, your phone checks the Intel or AMD hardware it runs on, and its NVIDIA chips through NVIDIA's service. then it encrypts your message to the enclave's key, with post-quantum encryption whenever near.ai offers it. if the hardware or key check fails, nothing is sent. if one can't finish, teemoon blocks or asks first.

  <a href="https://teemoon.ai/architecture"><picture><source media="(prefers-color-scheme: dark)" srcset="assets/architecture-dark.png"><img alt="Android (Kotlin), what each check rests on. The Intel and AMD reports are checked by near.ai's verifier, which carries its own cryptography and runs in Android's JavaScript engine. The event log, the NVIDIA token (read by Nimbus) and the pinned connection rest on Java's own cryptography. Build proofs, OHTTP, post-quantum messages, and message encryption and receipts for chat, embeddings and images rest on Bouncy Castle, with some hashes and AES-GCM from Java. One small piece is written by teemoon. OHTTP, embeddings and images are in the SDK and the app doesn't use them." src="assets/architecture-light.png" width="100%"></picture></a>

  we wrote the swift and kotlin versions of near.ai's [inference sdk](https://github.com/nearai/inference-sdk). they are in [our fork](https://github.com/teemoonai/inference-sdk), not in near.ai's own repository, and each teemoon release names the exact commit it is built from.

  - other cloud providers, and near.ai models outside enclaves, use ordinary TLS. they can read your messages. the app labels them.
  - each enclave has its own key, and teemoon can only check the enclaves near.ai lists. if near.ai offers no post-quantum key for a model, its enclaves share one key, and that chat's encryption is not post-quantum.
  - [details](SECURITY.md) and [what this does not prove](SECURITY.md#what-this-does-not-prove)
- **keys and chats.** your keys are encrypted under a key the Android Keystore holds. there are no analytics. the only permission teemoon asks for is notifications.
- **audits.** every release is reviewed for ways your keys or messages could leak, and [the results are published](https://github.com/teemoonai/audits/tree/main/client/teemoon-android), open findings included. it's teemoon's own AI-assisted review, not an outside firm's.
- **found a problem?** [report it privately](https://github.com/teemoonai/teemoon-android/security/advisories/new), not in a public issue. a claim that says more than the code checks counts as a security bug: [`SECURITY.md`](SECURITY.md).

## building and testing

you need JDK 25 and the Android SDK (platform 37). no API keys.

```
git submodule update --init            # near.ai's SDK, in vendor/inference-sdk
./gradlew :app:assembleDebug           # a debug build, beside the Play app
./gradlew test                         # the JVM suite, offline
./gradlew :app:verifyPaparazziDebug    # every screen against its snapshot
```

device and live tests are in [`docs/BUILDING.md`](docs/BUILDING.md), and the map of the code is in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md). the app follows [teemoon-ios](https://github.com/teemoonai/teemoon-ios); [`docs/ANDROID_NATIVE.md`](docs/ANDROID_NATIVE.md) lists what it does differently.

## contributing

bug reports and pull requests are welcome. a fix needs a test that fails without it. for anything large, open an issue first. see [`CONTRIBUTING.md`](CONTRIBUTING.md).

## cryptography notice

<details>
<summary>export and import notice for the cryptography in this app</summary>

this distribution includes cryptographic software. the country in which you currently reside may have restrictions on the import, possession, use, and/or re-export to another country of encryption software. before using it, check your country's laws and regulations concerning the import, possession, use, and re-export of encryption software. teemoon uses only standard, published algorithms (ML-KEM-768, ML-DSA-65, X25519, XChaCha20-Poly1305, HKDF-SHA256, HMAC-SHA256, Ed25519, ECDSA P-256, ECDSA P-384 (ES384), ECDSA secp256k1, SHA-256, SHA-384, SHA-512, Keccak-256, AES-256-GCM), over TLS. near.ai's E2EE v4 seal is X-Wing (ML-KEM-768 and X25519), HKDF-SHA256 and AES-256-GCM, and replies are signed with ML-DSA-65. for a model with no post-quantum key it is X25519, HKDF-SHA256 and XChaCha20-Poly1305, where SHA-512 turns the phone's per-request Ed25519 key into an X25519 key for opening the reply. each sealed request uses fresh key material; AES-256-GCM in the Android Keystore wraps your saved API keys; the signatures and hashes check enclave evidence, NVIDIA's token (ES384) and near.ai's reply signatures. near.ai's verifier modules, run in the sandbox, also check the RSA-PSS signatures in AMD's certificate chain.

</details>

## license

copyright 2026 ringzero ventures llc. licensed under the [GNU AGPLv3](https://www.gnu.org/licenses/agpl-3.0.html). third-party notices are in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
