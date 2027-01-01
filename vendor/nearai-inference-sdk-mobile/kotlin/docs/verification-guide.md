# Kotlin verification guide

Use the Kotlin SDK to verify deployments before sending a prompt and explicitly
verify response signatures after receiving a completion. This guide covers
Gateway clients, the verifier engine, streaming, policies, encryption, and
response verification on Android. See the [API reference](./api-reference.md)
for signatures, options, and result fields.

## Requirements

Requires Android 8.0 (API 26), Kotlin 2.5 and the `INTERNET` permission in your manifest. The Kotlin built into the
Android Gradle Plugin can be older: put `org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0` on your build's classpath.
With an older Kotlin the app doesn't compile, or its minified build stops at a class that its standard library lacks.
[Install the library](../README.md#install), then choose a model available to your account;
E2EE requires a model with supported attestation and encryption keys.

The test suite passes on a JVM, and the device tests on an Android emulator with API 35. The SDK has not
run on a physical phone or on API 26.
The examples have completed runs against NEAR AI's service on an emulator.

## The verifier engine

The SDK checks Intel TDX and AMD SEV-SNP evidence with NEAR AI's own WebAssembly verifiers. They
ship inside the library at pinned hashes. Android runs them in the JavaScript sandbox of Android System
WebView, through [Jetpack JavaScriptEngine](https://developer.android.com/jetpack/androidx/releases/javascriptengine).

Start the engine when your app starts, so that the first check doesn't wait for it:

```kotlin
AndroidVerifierEngine.create(context).warmUp()
```

`warmUp()` returns at once and may be called on the main thread. The engine is one per process.
Before a verifier module answers a real check, it must give the pinned answers to known questions: four for `snp-tdx-verifier.wasm`, two for `dcap.wasm`.

The device needs an enabled WebView, version 120 or later, whose sandbox runs WebAssembly.
Without one there is no other engine: verification fails with `verifier.engine_unavailable`, and no prompt
and no API key is sent (the request for the Gateway's report, which carries neither, has left by then). Tell the user what to do:

```kotlin
try {
    client.verify(model)
} catch (e: NearAIException) {
    when (e.engineUnavailableReason) {
        EngineUnavailableReason.NO_SANDBOX -> println("Update or enable Android System WebView (${e.details["detail"]})")
        null -> throw e
        else -> println("This device can't run the verifier: ${e.engineUnavailableReason}")
    }
}
```

**The app doesn't contain the code that computes the verdict.** The modules are pinned, but WebView
executes them and updates through the Play Store. The self-test catches an engine that
drifts on the known questions. It can't catch one that is wrong only elsewhere.

`InferenceClient` and `AttestationVerifier` run the engine off the main thread. If you call `SnpTdxVerifier` or
`DcapVerifier` yourself, use a background thread: on the main thread they throw
`VerifierException.CalledOnMainThread` when the engine isn't ready.

## Send and verify a completion

The Gateway client verifies Gateway evidence and every returned model report
before inference. This example enables E2EE and verifies the response before
printing it.

```kotlin
import ai.near.inference.ChatMessage
import ai.near.inference.android.InferenceClient

InferenceClient(context, apiKey, e2ee = true).use { client ->
    val completion = client.chat.completions.create(
        model = "z-ai/glm-5.3-flash",
        messages = listOf(ChatMessage.user("Hello!")),
    )
    val verified = client.verifyResponse(completion)
    println(verified.signatureKind)
    println(completion.choices.firstOrNull()?.message?.content)
}
```

E2EE defaults to `false`; set `e2ee = true` to enable it. A call that throws returns no answer,
and an answer whose receipt you have not verified is not verified.

## Verify a deployment before Chat

Call `verify(model)` when the user selects a model or opens a chat, so that the check is
done before their first message:

```kotlin
val evidence = client.verify("z-ai/glm-5.3-flash")
println("Verified at: ${evidence.verifiedAt}")
println("Gateway TCB: ${evidence.gateway.tcbStatus}")
evidence.models.forEachIndexed { index, attestation ->
    println("Report ${index + 1} TCB: ${attestation.tcbStatus}")
}
```

`verify(model)` returns the verified Gateway, all model reports, and the verification
time. Models without model attestation use Gateway-only verification, and `models` is empty.
E2EE and model deployment policies require model attestation.

This shows genuine hardware and what it measured. It does not show that NEAR AI published
that release. A [deployment policy](#configure-verification-and-deployment-policies)
is how your app restricts what it accepts.

Use `client.verify(model, forceRefresh = true)` to verify again before the hour is over.
Other requests can use the current session until it expires or a successful refresh replaces it.

## Use your own request types

There is no adapter for another vendor's SDK. An app that already builds its own JSON sends it
as it is and reads the reply's bytes:

```kotlin
val body = JsonNode.obj(
    "model" to JsonNode.of(model),
    "messages" to JsonNode.arr(JsonNode.obj("role" to JsonNode.of("user"), "content" to JsonNode.of("Hello!"))),
)
val completion = client.chat.completions.create(body.toBytes())
client.verifyResponse(completion)
println(completion.data.decodeToString())
```

`body.toBytes()` stands for the JSON your serializer writes. `InferenceClient` is also an `HttpTransport`:
`send` and `stream` take a `POST` to `chat/completions`, `responses` or `messages` under
`client.baseUrl` and return the reply whatever its status. Read the ID from the reply and
pass it to `verifyResponse(id)`.

## Streaming

Collect the stream, then verify it.

```kotlin
val stream = client.chat.completions.stream(model, listOf(ChatMessage.user("Hello!")))
stream.collect { chunk -> print(chunk.text) }
val receipt = client.verifyResponse(stream)
println("\nVerified ${receipt.signatureKind} response")
```

The text you show while the stream runs is not verified yet. Mark it so, or
hold it back until `verifyResponse` returns.

Nothing is sent until you collect. A v4 or post-quantum encrypted reply that was cut short makes `collect` throw. Others don't
always: a Chat or Responses reply that ends early but cleanly also returns, so look for a choice's `finishReason`, or
for the terminal event. Ending the collection early, or cancelling its coroutine, cancels the request, and the stream has no
receipt. A stream can be collected once: a second collection never sends the request again.

## Verify System One decisions

Create a Gateway client with E2EE and OHTTP disabled. Send structured questions
with `client.systemOne(model, state, questions)`, then call
`client.verifyResponse(decision)` before using `decision.answers`.

The [API reference](./api-reference.md#system-one) describes request
and result types. To try a complete application, run the
[decision example](../../examples/example-kotlin/src/main/kotlin/gateway/SystemOne.kt).

## Messages API

Gateway clients support Messages creation as JSON or SSE. Leave model E2EE
disabled. OHTTP is available with Ed25519. Messages use Gateway receipts.

```kotlin
val message = client.messages.create(
    model = "anthropic/claude-haiku-4-5", maxTokens = 128, messages = listOf(MessageParam.user("Hello")),
)
client.verifyResponse(message)
println(message.text)
```

For streaming, use `client.messages.stream(model, maxTokens, messages)` and verify the stream after `collect`.
Configure custom headers with `extraHeaders`, or with `headers` on the client.
See the [native example](../../examples/example-kotlin/src/main/kotlin/gateway/Messages.kt).

## Responses API

Gateway clients support Responses creation as JSON or SSE. Leave model E2EE
disabled. OHTTP is available with Ed25519. Responses use Gateway receipts.

```kotlin
val response = client.responses.create(
    model = "z-ai/glm-5.3-flash", input = JsonNode.of("Reply with the word ok."), store = false,
)
val receipt = client.verifyResponse(response)
println("${receipt.signatureKind} ${response.outputText}")
```

Use `client.responses.stream(model, input)` for SSE and verify the stream after `collect`.
See the [native example](../../examples/example-kotlin/src/main/kotlin/gateway/Responses.kt).

## Configure verification and deployment policies

The default policy accepts `UpToDate`, `OutOfDate`, and `TDRelaunchAdvised` TCB
statuses, rejects debug quotes, and verifies GPU evidence when present. Require
stricter status and GPU policies on the client:

```kotlin
val client = InferenceClient(
    context,
    apiKey,
    acceptedTcbStatuses = listOf(TcbStatus.UP_TO_DATE),
    requireGpuEvidence = true,
)
```

`gatewayAcceptedTcbStatuses` does the same for the Gateway.

Use `deploymentPolicy` for model-aware admission. For example, this client
checks every configured image repository against your build policies before prompts are sent:

```kotlin
val provenance = ImageProvenanceVerifier()
val policies = mapOf(
    "nearaidev/vllm-proxy-rs" to ImageProvenancePolicy("nearai/inference-proxy", ".github/workflows/build.yml"),
)
val client = InferenceClient(
    context,
    apiKey,
    deploymentPolicy = { model, deployment ->
        provenance.verifyDeploymentImageProvenance(deployment.appCompose, policies)
    },
)
```

Supply nonempty policies keyed by image repository, specifying the trusted GitHub repository,
workflow, and source constraints. Use `commit` to pin reviewed source. Every reference to a listed
image must have a literal SHA-256 digest. Other images are not verified.

`deploymentPolicy` runs for model deployments and receives the model name. For a check of the
Gateway's own deployment, pass `gatewayDeploymentVerifier`, which receives the deployment alone.
`modelDeploymentVerifier` runs before `deploymentPolicy`. If both are configured, both must pass.

These checks prove who built the images that a measured deployment names. They say nothing about
what the images do.

### What image provenance reads

The SDK's Sigstore verifier accepts the shape of GitHub's artifact attestations on
Sigstore's public instance today and refuses every other shape. It trusts the Sigstore root
pinned in the SDK and downloads a newer one only if you ask for it, below. Without that, new attestations fail when Sigstore adds a key,
until you pass a current root as `ProvenanceOptions(trustedRoot = …)` or update the SDK.
Older attestations keep verifying. The other direction matters more: a key or an authority that Sigstore
withdraws stays trusted here, and what it signed keeps verifying, until you pass a newer root or
update the SDK. Nothing warns that the pinned root is old. It is the root the Go SDK pins for its golden catalog (for build proofs that SDK downloads the current one), with two transparency logs (Rekor v1 and v2), one timestamp authority, one current certificate authority
and one current certificate transparency log, none with an end date. Compose files are read by a YAML library, as upstream's; a file that Docker or upstream could read differently is refused.

**To use Sigstore's current keys**, make one `SigstoreRootUpdates(store, UrlConnectionTransport())` for the process, with a
`SigstoreRootStore` over a file of your app, and set it as `SdkEnvironment.sigstoreRootUpdates`. The SDK then asks `tuf-repo-cdn.sigstore.dev`, one more host
for your app's list, at most once a week when it is about to check a build proof, once a day while that fails, and a check waits at most
eight seconds for it. When nobody can be reached it goes on with the newest root it has: `isTrustedRootStale` of the result says that nobody has
confirmed that one for a week or more, or that Sigstore has since replaced a key that vouched for its freshness. The Go SDK refuses there.
When Sigstore has replaced the keys that name the root, and what comes after could not be fetched yet, there is no root to check with:
`provenance.verification_failed` with `details["trusted_root"]` `withdrawn`. Nothing was decided about the build proof then, and a later check asks again. `isTrustedRootStoreFailing` says that your store fails: then nothing
is asked and the root stays as it is. Sigstore's server can see the IP address, the time, and which root version the phone has, not what is checked.

Requests go to `https://api.github.com`, with an optional `gitHubToken`. Don't ship a GitHub token in
an app: set `gitHubApiUrl` to a GitHub-compatible endpoint on your backend instead. The SDK then
never sends a token. It appends `/repos/{owner}/{repo}/attestations/{digest}?per_page=100` and
`/repos/{owner}/{repo}/contents/{file}?ref={commit}`. Your endpoint must preserve GitHub's
status codes, `Link` header, and response bodies.

## Images deployed by Compose Manager

A model's measured `appCompose` can describe its launcher rather than the containers started later.
Use a model deployment verifier to require authenticated deployment actions and
published-image provenance. The Compose file and the manager have independent policies:

```kotlin
val provenance = ImageProvenanceVerifier()
val modelImages = mapOf(
    "nearaidev/vllm-proxy-rs" to ImageProvenancePolicy("nearai/inference-proxy", ".github/workflows/build.yml"),
)
val managerImage = ComposeManagerImagePolicy(
    imageRepository = "nearaidev/compose-manager",
    build = ImageProvenancePolicy("nearai/compose-manager", ".github/workflows/build.yml"),
)
val client = InferenceClient(
    context,
    apiKey,
    modelDeploymentVerifier = { deployment ->
        provenance.verifyComposeManagerDeploymentImageProvenance(deployment, modelImages, managerImage)
    },
)
```

This checks container image builds recorded by Compose Manager, and requires that evidence in every
model report. Set source commit or ref pins to restrict accepted builds. See the
[API reference](./api-reference.md#image-build-provenance) for file selection and GitHub access options.

## Connect through an application proxy

An API key inside an app can be extracted from it. A proxy lets your backend keep the NEAR AI
API key while users' devices verify evidence and encrypt prompts.

Set `baseUrl` to your backend's API endpoint and `headers` to the credentials it accepts:

```kotlin
val client = InferenceClient(
    context,
    apiKey = null,
    e2ee = true,
    baseUrl = "https://api.example.com/v1",
    headers = HttpHeaders.of("Authorization" to "Bearer $userToken"),
    tlsBinding = false,
)
```

`tlsBinding = false` is needed because the observed certificate belongs to the proxy. The Gateway's
report is still verified, but nothing ties it to your connection and nothing is pinned.
Keep `e2ee` on, so that the proxy can't read or change the prompt.

The proxy must forward `/v1/model/{model}`, `/v1/attestation/report`,
`/v1/chat/completions`, `/v1/embeddings`, `/v1/images/generations`, `/v1/responses`, `/v1/messages`, and `/v1/signature/{id}`, and for System One
`POST /v1/systemone` with its `X-Generation-Id` response header. Preserve the URL-encoded model and
completion IDs, the request and response bodies, and the encryption headers. The proxy
authenticates the user and supplies its upstream NEAR AI credential. The request for the Gateway's
report carries no `Authorization`, `Api-Key` or `X-Api-Key`, so the proxy must answer it without one.

## Configure attestation service URLs

The built-in verifiers use these defaults:

| Service | URL |
| --- | --- |
| PCCS base | `https://api.trustedservices.intel.com` |
| AMD KDS base | `https://kdsintf.amd.com` |
| NRAS evidence | `https://nras.attestation.nvidia.com/v3/attest/gpu` |
| NVIDIA signing keys | `https://nras.attestation.nvidia.com/.well-known/jwks.json` |

The built-in verifiers reuse verified Intel DCAP collateral, AMD KDS collateral
and NVIDIA signing keys for up to 30 seconds per service URL, including custom
URLs. They verify every report and submit each GPU payload to NRAS once. If
the signing keys expire while waiting for the verdict or lack its key ID, the
SDK refreshes them once without resubmitting the payload. Caller-supplied
collateral bypasses these downloads and caches.

For Intel PCCS and AMD KDS, include any proxy path prefix in the base URL
and omit query strings and fragments. Set `nrasUrl` to the full NRAS POST URL. The SDK still
fetches signing keys from NVIDIA unless you set `jwksUrl` to a trusted key endpoint.

```kotlin
val environment = SdkEnvironment(context)
val cpu = CpuVerifiers(
    intel = IntelCpuVerifier.default("https://attestation.example.com/pccs", environment),
    amd = AmdCpuVerifier.default("https://attestation.example.com/kds", environment),
)
val gpu = GpuVerifiers(
    NvidiaGpuVerifier.default(
        nrasUrl = "https://attestation.example.com/nras/v3/attest/gpu",
        jwksUrl = "https://attestation.example.com/nras/.well-known/jwks.json",
        environment = environment,
    ),
)
val client = InferenceClient(apiKey, cpu = cpu, gpu = gpu, gatewayCpu = cpu, environment = environment)
```

The functions of `AttestationVerifier` take `cpu` and `gpu` as well. `SdkEnvironment(context)` brings the engine that
runs the verifiers.

### Hosts the SDK contacts

With nothing configured, the SDK sends requests to `cloud-api.near.ai`, `kdsintf.amd.com`,
`api.trustedservices.intel.com`, `certificates.trustedservices.intel.com` and
`nras.attestation.nvidia.com`, and for image provenance to `api.github.com`. With `sigstoreRootUpdates` set, one more:
`tuf-repo-cdn.sigstore.dev`. The SDK has no analytics.
Its requests don't name your app, the device, or its languages.

### AMD model reports

A model report can contain either Intel TDX or AMD SEV-SNP evidence.
For AMD, check `runtimeMeasurements.snpLaunchMeasurement` in your deployment policy.
The SDK leaves the OS image hash unset.

The built-in verifier fetches the revocation list and any missing certificates
from AMD KDS. Concurrent checks share downloads for the same URL.
On HTTP 429, it waits for the delay in
`Retry-After`, or 10 seconds if the header is unavailable. It retries once if
the wait fits within the original 15-second timeout. After that the SDK leaves the URL alone for as
long as the service asked, up to an hour. Checks that need it fail at once with
`details["reason"]` set to `busy`.

## Encryption and TLS binding

E2EE uses v4 to encrypt the full request and response payloads. The model name and stream flag remain visible for routing.
For Chat, set `e2eeVersion = E2eeVersion.V3` to use v3 field encryption. With `SigningAlgorithm.ML_DSA_65` or `ML_DSA_87`
the key exchange and the signatures are [post-quantum](../../docs/post-quantum.md).
[Wire protocol](https://github.com/nearai/inference-proxy/blob/main/docs/e2ee.md)

v3 protects less. It encrypts message content, reasoning, names, refusals, audio data, and tool
names, descriptions, parameters and arguments. Roles, the number and order of messages, sampling settings, tool-call
IDs, `usage` and `finish_reason` stay readable, and whoever carries the request can change them.
With v3, only the verified receipt authenticates the exchange.

Enable `ohttp = true` to encrypt encapsulated requests and responses to the Gateway. `Authorization` and configured forwarded headers remain on
the outer HTTP request, so the relay reads the API key. OHTTP requires Ed25519 and can be combined with E2EE. See the
[encryption reference](./api-reference.md#encryption-and-transport) for standalone transport helpers.

Gateway requests use attested TLS pinning by default. The SDK compares the server's key inside the
TLS handshake, before any byte of the request is written, and never resumes a TLS session. The
default transport uses `HttpsURLConnection`. It refuses to run while your app has a process-wide
`CookieHandler` or `ResponseCache` installed, and a permissive process-wide `HostnameVerifier`
weakens it as it does every `HttpsURLConnection`.

The SDK uses Bouncy Castle's classes directly and registers no provider. If your app
also depends on Bouncy Castle, use `bcprov-jdk18on` 1.86 or later, and don't mix it with
`bcprov-jdk15on` or `bcprov-jdk15to18`.

### Use OkHttp

An app that already ships OkHttp can send the SDK's requests through it. Build the optional
transport with `./gradlew :okhttp:jar` in `kotlin/`, and add
`kotlin/okhttp/build/libs/inference-sdk-okhttp-0.0.0.jar` and your OkHttp version to the app:

```kotlin
import ai.near.inference.android.InferenceClient
import ai.near.inference.okhttp.OkHttpTransport

val client = InferenceClient(context, apiKey, transport = OkHttpTransport(okHttpClient))
```

It is built against OkHttp 4.12.0, and the same source passes its tests with 5.5.0.
**OkHttp 5.5.0 needs `compileSdk` 37 in your app**: its Android artifact asks for it, whatever this SDK
does. The SDK itself compiles with 36.

The transport keeps your client's dispatcher, proxy, DNS, protocols and interceptors. It replaces the TLS
settings, cookies, cache, authenticators, redirects and retries. Your interceptors can
still change a request or a reply. If you have any, or write your own `HttpTransport`, run
`TransportConformance` from the `:testing` project against it in your tests.

## Manual verification

For applications that own HTTP requests, use the standalone APIs in this order:

1. Create an `AttestationClient` and fetch Gateway evidence with a fresh binding.
2. Authenticate the report with `verifyGatewayAttestation`.
3. Build a `PinnedTransport` with the verified Gateway fingerprint. Use it for Chat and as the
   transport of the client that fetches model evidence and signatures.
4. Check the model metadata. If it supports NEAR model attestation, require at
   least one report and verify every report with `verifyModelAttestation`.
5. If encrypting manually, pass a verified model key to `PreparedE2eeChatRequest`.
   Retain the exact encrypted request and response bytes before decrypting.
6. Fetch the completion signature and verify its kind with `verifyModelResponse`
   or `verifyGatewayResponse` on the corresponding verified attestation.

Steps 1 to 4 verify the Gateway, pin its key, and verify the model:

```kotlin
val verifier = AttestationVerifier(SdkEnvironment(context))
val bootstrap = AttestationClient(apiKey)
val fetchedGateway = bootstrap.fetchGatewayAttestation(SigningAlgorithm.ED25519)
val gateway = verifier.verifyGatewayAttestation(fetchedGateway.attestation, fetchedGateway.clientBinding)

val pin = checkNotNull(gateway.spkiFingerprint) { "The Gateway attested no TLS key" }
val http = PinnedTransport(UrlConnectionTransport(), pin)
val api = AttestationClient(apiKey, environment = SdkEnvironment(transport = http))

// This example permits Gateway-only verification. If your application requires
// model attestation, throw when this check is false.
val models = if (api.fetchModelMetadata(model).supportsNearModelAttestation) {
    val fetched = api.fetchModelAttestations(model, signingAlgorithm = SigningAlgorithm.ED25519)
    check(fetched.attestations.isNotEmpty()) { "The Gateway returned no model attestations" }
    fetched.attestations.map { verifier.verifyModelAttestation(it, fetched.clientBinding) }
} else {
    emptyList()
}
```

Steps 5 and 6 encrypt to a verified model key, send, and check the receipt:

```kotlin
val selected = models.first { it.signingPublicKey != null }
val body = JsonNode.obj(
    "model" to JsonNode.of(model),
    "messages" to JsonNode.arr(JsonNode.obj("role" to JsonNode.of("user"), "content" to JsonNode.of("Hello!"))),
)
val prepared = PreparedE2eeChatRequest.prepare(
    TransportRequest(
        method = "POST",
        url = "https://cloud-api.near.ai/v1/chat/completions",
        headers = HttpHeaders.of("Authorization" to "Bearer $apiKey", "Content-Type" to "application/json"),
        body = body.toBytes(),
        timeout = 120.seconds,
    ),
    selected.e2eeModelKey(),
)
val response = http.send(prepared.request)
check(response.status == 200) { "Chat request failed (${response.status})" }
val plaintext = JsonNode.parse(prepared.decryptJson(response.body))

val signature = api.fetchCompletionSignature(plaintext["id"]?.stringValue ?: "", SigningAlgorithm.ED25519)
val sent = checkNotNull(prepared.request.body)
if (signature.kind == SignatureKind.PROVIDER_TEE) {
    selected.verifyModelResponse(sent, response.body, signature)
} else {
    gateway.verifyGatewayResponse(sent, response.body, signature)
}
```

Keep the exact encrypted request and response bytes for signature verification.
See the [bare example](../../examples/example-kotlin/src/main/kotlin/gateway/ChatCompletionsBare.kt) for the complete flow with streaming.

`provider_tee` receipts verify a model signature; `gateway` receipts verify a
Gateway signature over the request and response bytes.

## Retention and lifecycle

Keep one `InferenceClient` for the life of the app, for example in your `Application`, not in an
activity or a view model. Callers that ask for one model at the same time share one verification.
`close()` cancels what is running, forgets every session and captured response, and returns at once.
`closeAndJoin()` waits until all of it has ended.

Set `attestationTtl` to control deployment verification reuse; `Duration.ZERO`
verifies every request. Verify responses before `responseTtl` expires.
Both default to one hour. Request and response bytes are kept in memory only, until the
response is verified or expires.

If the Gateway's TLS key changes, requests fail with `binding.spki_fingerprint_mismatch` until the
session expires. Call `verify(model, forceRefresh = true)` to verify the new key at once.

Keep Intel's and AMD's public documents between launches, so that the first check needs fewer downloads and an
outage of their servers is no outage of yours, in a transport of your own: the SDK asks for each document through
`transport` and verifies whatever it is given, every time, down to the document's own end date. The SDK itself writes
nothing. A transport that keeps documents owes four things:

- write a document only after a verification with it succeeded;
- after a refusal, remove what was kept and ask again, unless the evidence itself was refused;
- ask again after about an hour, because a revocation published since is not seen until then;
- never keep NVIDIA's signing keys: nothing signs them, so a changed copy could make a forged verdict pass.

The suite tests time with an injected clock. What happens when the device sleeps in the
middle of a stream has not been tested.

## Signature lookup access and retries

**A bearer credential is required for the Gateway signature API.** Configure
`apiKey`, or supply an `Authorization` header through `headers` while leaving the API key null.
A configured API key takes precedence over the supplied header.

For workspace-scoped lookup, use a key from the organization and workspace that
created the completion. A different key in that same workspace is sufficient.
When inference and attestation use separate clients, configure credentials on both.

A signature HTTP 404 can mean that the signature is not ready, the ID is unknown,
the caller is outside its owning workspace, or the stored signature has no owner
metadata. The SDK can't tell these apart. It marks the error retryable, which permits another
attempt and does not promise success. Signature fetch methods make one request per call.
Bound your retries by both attempt count and a deadline. Do not repeat inference to recover a
missing receipt.

## Handle errors

```kotlin
try {
    val completion = client.chat.completions.create(model, listOf(ChatMessage.user("Hello!")))
    client.verifyResponse(completion)
} catch (e: NearAIException) {
    val unanswered = listOf(ErrorCode.VERIFIER_ENGINE_UNAVAILABLE, ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, ErrorCode.GPU_NRAS_REQUEST_FAILED)
    if (e.verifierFailure != null || e.code in unanswered) {
        println("Not verified: a service or the verifier gave no answer. ${e.code}")
    } else {
        println("${e.code} ${e.isRetryable} ${e.details}")
    }
}
```

The first branch separates "nobody could check this" from "this was checked and refused". Neither is
verified. A call returns a value only when every check passed. A cancelled call throws
`CancellationException`; let it through.

A server that can't be connected to within 15 seconds fails the request with `api.transport_failed` and
`details["reason"]` `connect_timeout`: nothing was sent. The request's own `timeout` is the wait for the answer.
On a desktop JVM, `UrlConnectionTransport` gives the status of a refused login (401) but not the server's error text. OkHttp gives both.

A wrong device clock makes honest evidence fail, because certificates and verdicts have dates. For NVIDIA's
verdict, `details["reason"]` then says `not_yet_valid` or `expired`. The SDK accepts a verdict that starts up to five seconds
after the device's time, because NVIDIA's own clock can be that far ahead; the other SDKs refuse it. `clockLeeway` allows more, up to two minutes,
and then for the end of the verdict too.

Bouncy Castle, which checks Ed25519 on Android, accepts some deliberately ambiguous signatures that
NEAR AI's Go SDK refuses. Only the holder of the attested key could make one. Don't take a receipt that
verified on Android as proof that it would verify everywhere.

If signature retrieval fails transiently, retry `verifyResponse` for the existing completion.
