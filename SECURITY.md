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
UI chrome (the full account of the checks both apps share is the
iOS repo's [`ATTESTATION.md`](https://github.com/teemoonai/teemoon-ios/blob/main/ATTESTATION.md); what Android's
does not prove is [below](#what-this-does-not-prove);
known limits found since are in [`CHANGELOG.md`](CHANGELOG.md), and where Android differs, [`docs/ANDROID_NATIVE.md`](docs/ANDROID_NATIVE.md)):

- TDX quote parsing and structural validation (`confidential/TdxQuote.kt`)
- DCAP cryptographic verification (`confidential/DcapService.kt`) and AMD SEV-SNP report verification (`confidential/SnpHardware.kt`), by teemoon's port of near.ai's SDK (`vendor/nearai-inference-sdk-mobile`, called from `confidential/NearSdk.kt`; this port is teemoon's work, not a near.ai release; the SDK also carries OHTTP, which teemoon doesn't use, so near.ai sees your IP address): it fetches Intel's and AMD's signed collateral and runs near.ai's own verifier modules (`dcap.wasm`, `snp-tdx-verifier.wasm`, pinned by SHA-256) in its engine (`confidential/NearSdkVerifiers.kt`). Since 1.3.0 the modules run in V8 inside the WebView provider's isolated sandbox process (Jetpack JavaScriptEngine), not in teemoon's process: the verifier's answer is computed there, by engine code that is not in teemoon's APK and updates through Play with WebView. The APK carries and pins the modules, the JavaScript glue around them (`verifier-glue.js`) and six self-test requests; every new engine isolate must give the pinned answers to those requests before it is handed a real one, and a phone whose WebView cannot run the modules is "couldn't check" and blocks, never a pass. The request (attestation and collateral, public data) and the reply cross that process boundary. Design: [`docs/JSENGINE_VERIFIER_DESIGN.md`](docs/JSENGINE_VERIFIER_DESIGN.md)
- Sigstore/Rekor provenance checks on the enclave image (`confidential/ProvenanceVerifier.kt`), by the Sigstore module
  of teemoon's port of near.ai's SDK (`vendor/nearai-inference-sdk-mobile/kotlin/sigstore`), and the fetch of Sigstore's current keys
  from `tuf-repo-cdn.sigstore.dev` (`confidential/SigstoreKeys.kt`): only with a build proof of a near.ai image in hand, with no cookie and nothing
  that names the app, the phone or a chat; the server can see the phone's IP address, the time and which version
  of the keys the phone has, not what is checked
- NVIDIA Remote Attestation Service (NRAS) handling of GPU evidence: the GPU verdict is computed by
  NVIDIA's service (nras.attestation.nvidia.com), not on the phone; the app checks the signature on its
  answer (ES384, by Nimbus JOSE+JWT inside the same SDK, with the phone's own provider) and what it says (`confidential/NearSdk.kt`)
- E2EE: near.ai's v4 envelope, the seal of the whole request and the reply opener: X-Wing (ML-KEM-768 and
  X25519) with AES-256-GCM, or X25519 with XChaCha20-Poly1305 for a model with no post-quantum key
  (teemoon's port of near.ai's SDK, called from `confidential/E2EESeal.kt`), the binding of the
  encryption key to the model quote's `report_data`, and the reply signatures: a reply counts as
  verified only when the model node's key, bound to its quote, signed it; a signature by the
  gateway's key is gateway trust only (`confidential/TeeSignature.kt`)
- the send check (`confidential/SendGate.kt`): whether a message or a chat title may go, and whether it must be encrypted.
  The network code sends only with the permit this check gives (`SendPermit`)
- the pause after a reply that fails its signature check (`confidential/SignatureHold.kt`): what starts it, what ends it, and
  that no message or chat title goes to that model meanwhile
- the pin of near.ai's gateway: its TLS key bound by its quote, and the pinned connection the
  sealed requests use (`confidential/GatewayTLS.kt`)
- the cleartext gate: nothing public is ever reached over plain HTTP
  (`providers/TeemoonHttp.kt`, `providers/Provider.kt`)
- the gateway pin and its known limit: five requests carry the near.ai API key to near.ai
  hosts outside the pin, under the system's certificate checks alone; they are listed in
  [`docs/ANDROID_NATIVE.md`](docs/ANDROID_NATIVE.md) under "What the gateway pin does not cover"

### what blocks a send, and what asks first

near.ai models that run in attested secure enclaves are sealed end to end, and your phone verifies the enclave itself.
near.ai models outside its enclaves, near.ai's /v1/messages and every other cloud provider are plain TLS, and the app says so on the row.

- **Checked:** the Intel TDX quote against Intel's data, or an AMD SEV-SNP report against AMD's certificate chain; the GPU evidence, judged by NVIDIA's service and not on the phone; and, in a separate probe of the model's host, that its certificate is the one its attestation names.
- **Whose code:** the TDX and AMD hardware checks are near.ai's own verifier modules from its SDK, `dcap.wasm` and `snp-tdx-verifier.wasm`, pinned by SHA-256 and run on the phone in Android's JavaScript sandbox (V8 in WebView's isolated process, not teemoon's). Those two files are near.ai's code; what calls them is teemoon's port of near.ai's SDK, and the policy after their answer, the key and certificate bindings and the encryption are teemoon's.
- **AMD's key server:** to check a model running on AMD hardware, teemoon asks AMD's key server (kdsintf.amd.com) for that chip's certificate. the request names the chip, not you or your chat.
- **Every listed enclave:** since 1.1.1 the app checks every enclave near.ai lists for the model before a sealed send, and the worst result wins.
- **The seal and the pin:** the message goes in near.ai's E2EE v4 envelope, over a connection to near.ai's gateway pinned to the key the gateway's own attestation binds, once the phone has verified that binding.
- **The gateway:** when near.ai's gateway gives no attestation at all (it didn't come), a sealed send asks first, and "send anyway" sends it sealed over ordinary TLS, not pinned; one that came and could not be verified, or is no report, blocks; a verified gateway attestation that leaves out its certificate's key, or names another, blocks.
- **Outside the pin:** chats to near.ai models outside its enclaves, and a send after "send anyway", carry your near.ai key outside the pin, under ordinary TLS, as [`docs/ANDROID_NATIVE.md`](docs/ANDROID_NATIVE.md) lists under "what the gateway pin does not cover".
- **Blocks:** a failed check of the enclave's hardware, key, certificate or boot log blocks sending, and so does an action log its quote contradicts or a running file that doesn't match the hash the action log pins.
- **The boot log:** near.ai sends a report's boot log twice, as the report's own `event_log` and in `info.tcb_info`. teemoon reads the copy that replays exactly to the quote's RTMR3, and every fact comes from it. The other copy may be behind it or go on beyond it, and nothing is read from it. The report is refused if no copy replays, if the two say something different where both have an entry, if the part only the other copy has names the guest (compose file, guest OS, instance, app, key service), or if either copy can't be read. The compose manager's log, which comes with its own quote, is not one of the two. For a report near.ai's SDK verified, the SDK's reading of the report's own `event_log` counts too, and teemoon's reading of the copies must say the same.
- **A reply that fails its signature check:** teemoon stops sending to that near.ai model and checks its enclaves again. If they pass, you choose whether to send; if they fail, or the check can't finish, sending stays blocked. If a second reply fails before one checks out, no message goes to that model until the app is restarted. A signature that doesn't arrive, or that teemoon can't read, blocks nothing. The pause is kept in memory only.
- **Blocks when unfinished:** a check it can't finish blocks too, with no "send anyway", when near.ai's verifier module itself fails on the phone, a revocation list is out of date, AMD's key server gives no certificate for the chip, the enclave list didn't load, the model host's report never came, or Intel can't be reached and none of its data for the gateway's or an enclave's quote is kept on the phone.
- **Asks first:** it asks first, with "send anyway", when NVIDIA's service or the probe of the model host's certificate can't be reached, when Intel can't be reached for the model host's own quote, when the enclave sent no GPU evidence, or when teemoon's own code around near.ai's verifier fails.
- **A file check can end after a send:** the comparison of the running compose file and model recipe with the action log's pins runs after the hardware and key checks and does not hold a send. A mismatch found after a send blocks the next one; a file that can't be fetched, or is too large to read, does not block.
- **Information only:** enclave images are traced to published source where near.ai publishes a signed build record. that tracing never blocks a send, and neither does a missing compose-manager quote on its own. The signatures are checked with sigstore's current keys, fetched from `tuf-repo-cdn.sigstore.dev` ([below](#what-this-does-not-prove) says when, and what it can see).

### what this does not prove

- **A request to Sigstore for its current keys.** to check who built near.ai's images, teemoon asks sigstore's server (tuf-repo-cdn.sigstore.dev) for the keys it uses now. it can see your IP address, the time and which version of the keys your phone has, not you, your chat or the image.
  It is asked only when a build proof of a near.ai image is about to be checked: about once a week, once a day while it can't be
  reached, at most once a day more when a proof names a key teemoon doesn't have, and at most once a
  minute while the keys it has were withdrawn and newer ones aren't here. So never at launch and never for another
  provider. Each request is a plain GET of a public file, made by the SDK, with no
  credential, no cookie and no app or device name (`confidential/SigstoreKeys.kt`). Its answer is checked against keys in the app and kept on the
  phone, out of backups. Neither the check of the enclaves nor a message waits for it; the image rows may come up to eight seconds later.
- **No forward secrecy per message.** Each request is sealed with fresh key material to a key the enclave
  holds (`confidential/E2EESeal.kt`), and each reply is keyed from that request's secret. Anyone who later
  obtains the enclave's key can open requests and replies captured on the way. A post-quantum key belongs to
  one enclave. When it is replaced, and whether the old one is erased, is near.ai's to say; the app can't
  check either. The key of a model with no post-quantum key is long-lived and the same on every request.
- **One key, many enclaves, without post-quantum.** With post-quantum encryption each enclave has its own
  key, and the app seals only to one it checked. For a model with no post-quantum key, its enclaves share one
  key, and near.ai's key service decides which get it. The app checks every enclave near.ai lists before a
  sealed send; an enclave the key service admits that near.ai doesn't list is not checked.
- **near.ai can hold back post-quantum.** When near.ai says it has no post-quantum key for a model, the app
  uses the earlier encryption and the trust page says so. That answer is not signed, so a dishonest gateway
  could force it. The earlier encryption still goes only to an enclave that passed the checks.
- **On Intel hardware, the guest system says itself which image it is.** The boot registers (MRTD, RTMR0–2)
  are in the quote, but the app doesn't compare them with a published build. The compose file's fingerprint
  is in the quote too; that the images it names are what runs depends on the guest system being the one it
  reports. On AMD hardware the launch measurement is recomputed from the guest image.
- **The pin is not everywhere.** A sealed chat is pinned to the gateway's attested key, and near.ai's
  attestation reports are asked for without your key. So is the enclave list, unless this phone verified
  the gateway in the last hour or near.ai wants the key for the list, and then the key goes on a
  connection pinned to the gateway that verified. Chats to near.ai models outside its enclaves or on
  `/v1/messages`, and a send after "send anyway" with no gateway proof, carry the key outside the pin (above).
- **The verifier's engine is not in the APK.** near.ai's modules, the glue and the self-test answers
  are pinned; V8 inside WebView is not, and updates through Play (below).
- **near.ai's gateway sees what is around the seal.** The gateway ends TLS, so near.ai sees your API key,
  your IP address, the model name and the stream flag in the clear; only `encrypted_request` (the
  messages and the rest of the request) is sealed (`confidential/E2EESeal.kt`).
- **near.ai operates the hosts.** Attestation shows which code runs on which hardware; it can't rule out
  physical or side-channel attacks by whoever has the machines.
- **Only the model node's key verifies a reply.** A reply counts as verified when it is signed by the
  model node's key, bound to that node's quote. The gateway's signature on a reply is gateway trust only:
  it shows near.ai's gateway passed the reply on, not that the model's enclave wrote it.
- **The GPU verdict is NVIDIA's.** The GPU evidence is judged by NVIDIA's attestation service,
  not on the phone; the phone checks NVIDIA's signed answer.
- **Only near.ai's enclaves are end-to-end encrypted.** near.ai models outside its enclaves, near.ai's
  `/v1/messages`, and every other cloud provider are plain TLS: the provider sees what you send.

### the verifier's engine is the verifier's alone

Jetpack JavaScriptEngine gives an app one sandbox process, shared by every isolate the app
makes. The verifier's answer is computed in it, and a heap-limit hit by any isolate kills it
for all of them (the check that was running ends as "couldn't check" and blocks). So:

- **Only the verifier engine package uses it.** No class outside
  `ai.near.inference.verifier.android` (the SDK's adapter, built by `:nearai-verifier-android`;
  that package itself, not a subpackage) may reference `androidx.javascriptengine`, and no build
  script but that module's and the vendored adapter's declares the dependency, by name or through
  a version-catalog alias or bundle (the catalog is read and each alias resolved). Skills, and
  anything else that runs third-party or model-written JavaScript, run in WebView renderers,
  never in this engine.
- **The app cannot reach the sandbox except through the engine.** The engine's seam
  (`SandboxConnector`, `PendingSandbox`, `Sandbox`, `SandboxIsolate`), its test hooks
  (`EngineHooks`, `callUnpinned`, `withHooks`), the adapter's `AndroidSandboxConnector` and the
  engine's factory are `internal` to the SDK (the adapter compiles as the core's friend), so
  Kotlin app code gets a `WasmEngine` from `AndroidVerifierEngine.create(context)` (the process's
  one engine, holding the one sandbox connection) and nothing that evaluates its own JavaScript.
  Kotlin's `internal` is public in bytecode, so the rule is also checked on the compiled classes:
  no class outside `ai.near.inference.verifier` names the seam, the hooks or the connector, and
  only `AppState` (and the classes compiled out of it) names `AndroidVerifierEngine`.
- **Enforced by** `JsEngineConfinementTest` (app unit tests, which fail the build): the constant
  pool of every main class compiled for the debug, release and benchmark variants of every module,
  and every build script and the catalog. Test and instrumented classes are not scanned (they do
  not ship); the adapter's own instrumented test, `SandboxSeamDeviceTest`, drives the seam as its
  friend.
- **A heap-limit hit is a local fault**, never retried within that check; the sandbox is
  reconnected for the next check, which self-tests again (design §3).
- **A hung sandbox costs checks, never a pass, and never pins the engine.** Every call into the
  sandbox is bounded by the check's deadline. At the deadline the engine forgets the isolate and
  the sandbox and closes them on a thread of its own, outside its lock, without waiting: Jetpack
  JavaScriptEngine 1.0.0's `close()` waits for a `createIsolate` or `provideNamedData` that is
  stuck in its binder call, and that wait once held the caller and the engine's lock past every
  later check's deadline. The sandbox is closed before its isolates, so only a stuck
  `createIsolate` keeps the library's one connection: the next check waits for that close until
  its own deadline and is then couldn't-check, a fault that clears when the stuck call returns or
  the sandbox process dies; otherwise at app restart. After any other kill the next check waits
  for the close and reconnects. A sandbox that dies while connecting is a fault too, never "this
  phone has no sandbox" (design §3, §11).
- **Its Guava is pinned and verified.** Jetpack JavaScriptEngine 1.0.0 brings Guava
  31.1-android (and failureaccess 1.0.1), pinned with `strictly` in `:nearai-verifier-android`;
  every `com.google.guava` artifact the build resolves is checksummed in
  `gradle/verification-metadata.xml`, none trusted unverified. Its known advisories,
  CVE-2020-8908 and CVE-2023-2976, are temporary-directory issues in `Files.createTempDir` and
  `FileBackedOutputStream`, paths neither the engine nor teemoon calls (the engine uses
  `ListenableFuture`).

### what the self-test cannot catch

The per-isolate self-test runs the pinned vectors once, on a fresh isolate, before any real
request: it proves the engine gives the right answers **cold**. It cannot catch a miscompile in
V8's optimizing tier. V8 runs a module first in its baseline compiler and recompiles hot
functions with its optimizing compiler only after warm-up, so a bug there appears after the
self-test has passed and could change a later verdict without failing anything on the phone.
Nothing in the app detects that case. What covers it is outside the app: the device suite
`JsEngineDriftDeviceTest` runs all 38 cross-check requests and then 200 warm iterations of each
on one engine, every reply against its pinned hash, and it
is to be run by hand for each new WebView version. That is a sample, run after the
version ships, on the devices it is run on; it is not a guarantee for every phone.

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
