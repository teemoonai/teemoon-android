# Kotlin SDK API reference

`InferenceClient` verifies Gateway and model deployments before sending inference requests.

[Chat Completions](#chat-completions) · [Embeddings](#embeddings) · [Images](#images) · [Responses](#responses) · [Messages](#messages) · [System One](#system-one)

## Client setup

```kotlin
import ai.near.inference.android.InferenceClient

val client = InferenceClient(context, apiKey)
```

`ai.near.inference.android.InferenceClient` makes the client with the device's verifier engine. It
returns an `ai.near.inference.InferenceClient`, whose package holds the other types on this page.
From Java, call `InferenceClients.create(context, apiKey)`. Keep one client for the life of the
app and call `close()` when you are done with it.

The client is also an `HttpTransport`. An app with its own request and response types passes
a `TransportRequest` to `client.send` or `client.stream`. `client.baseUrl` is the
configured API root. There is no adapter for another vendor's SDK.

Functions that make requests are `suspend`. Every reply keeps its JSON: `json` is a `JsonNode`, and
`data` is the text as received. `create` and `stream` take more request members in `extraBody` and
more header fields in `extraHeaders`, or the whole request as JSON bytes.
`stream` returns an `InferenceStream`, a `Flow` you collect once. Nothing is sent until you do.

## Chat Completions

`POST /v1/chat/completions`

```kotlin
val completion = client.chat.completions.create(model, listOf(ChatMessage.user("Hello")))
client.verifyResponse(completion)
```

Returns a `ChatCompletion`. Chat supports optional E2EE to a verified model key. For streaming,
call `chat.completions.stream`, collect its `ChatCompletionChunk` values, and pass the stream
itself to `verifyResponse`.
[Chat example](../../examples/example-kotlin/src/main/kotlin/gateway/ChatCompletions.kt)

## Embeddings

`POST /v1/embeddings`

```kotlin
val list = client.embeddings.create(model, JsonNode.arr(JsonNode.of("hello"), JsonNode.of("world")))
client.verifyResponse(list)
println(list.embeddings.map { it.vector?.size })
```

Returns a `CreateEmbeddingResponse` with `id`, `model`, `embeddings` (each with `index` and either `vector` or `encoded`) and `usage`.
Embeddings are never streamed. E2EE needs v4 and the default model key, or ML-DSA. With Ed25519 or ECDSA,
the model signs the receipt with or without E2EE. With ML-DSA, the Gateway signs plaintext replies, whose `id` is the
`Inference-Id` header, and the model signs E2EE v4 replies.
[Embeddings example](../../examples/example-kotlin/src/main/kotlin/gateway/Embeddings.kt)

## Images

`POST /v1/images/generations`

```kotlin
val list = client.images.generate(model, "A sailboat")
client.verifyResponse(list)
println(list.images.map { it.url ?: it.base64 })
```

Returns an `ImagesResponse` with `id`, `created` and `images` (each with `url` or `base64`, and `revisedPrompt`). The rules of
Embeddings above apply.
[Image generation example](../../examples/example-kotlin/src/main/kotlin/gateway/ImageGeneration.kt)

## Responses

`POST /v1/responses`

```kotlin
val response = client.responses.create(model, JsonNode.of("Hello"), store = false)
client.verifyResponse(response)
println(response.outputText)
```

Returns a `ModelResponse` with a Gateway receipt. Send `store = false` for a stateless response.
For streaming, call `responses.stream`. Keep `e2ee` off. OHTTP is available.
[Responses example](../../examples/example-kotlin/src/main/kotlin/gateway/Responses.kt)

## Messages

`POST /v1/messages`

```kotlin
val message = client.messages.create(model, maxTokens = 128, messages = listOf(MessageParam.user("Hello")))
client.verifyResponse(message)
println(message.text)
```

Returns an `AssistantMessage` with a Gateway receipt. For streaming, call `messages.stream`.
Keep `e2ee` off. OHTTP is available.
[Messages example](../../examples/example-kotlin/src/main/kotlin/gateway/Messages.kt)

## System One

`POST /v1/systemone`

```kotlin
val decision = client.systemOne(
    model = model,
    state = JsonNode.of("I was charged twice."),
    questions = mapOf(
        "team" to SystemOneDecisionQuestion.Choice(
            instructions = JsonNode.of("Which team should handle this?"),
            criteria = mapOf("billing" to JsonNode.of("Payments"), "support" to JsonNode.of("Technical issues")),
        ),
    ),
)
client.verifyResponse(decision)
val team = decision.answers["team"] as? SystemOneDecisionAnswer.Choice
println(team?.choice)
```

Disable E2EE and OHTTP. Streaming is unsupported. Each named `Noul`, `Choice`, `Score`, or `Box`
question requires instructions (a string, object or array). Use `assets` with
`SystemOneImageAsset` for PNG or JPEG images and `extraHeaders` for per-call headers.
A decision keeps its whole reply: `json` holds every member, the ones the typed fields leave out too, and
`data` the bytes its receipt covers. A refusal (`api.http_status`) carries the Gateway's `body` and, when it names one, `retryAfterMs`.
[System One example](../../examples/example-kotlin/src/main/kotlin/gateway/SystemOne.kt)

## Client options

Every option is a parameter with a default.

| Parameter | Use |
| --- | --- |
| `maxRetries` | Extra inference attempts (default `0`). Every `create`, `stream`, `systemOne` and `send` call also takes its own `maxRetries`. |
| `apiKey`, `headers` | Bearer credential and additional request headers. |
| `baseUrl` | API root. Defaults to `https://cloud-api.near.ai/v1`. |
| `signingAlgorithm` | `ED25519` by default, or `ECDSA`, `ML_DSA_65`, `ML_DSA_87`. ML-DSA refuses `ohttp` and `E2eeVersion.V3`. [Post-quantum inference](../../docs/post-quantum.md) |
| `e2ee`, `e2eeVersion` | E2EE for Chat, Embeddings and images is off by default. When enabled, v4 encrypts the full payload. Set `e2eeVersion = E2eeVersion.V3` to use v3 field encryption. |
| `modelKeyMode` | `EPHEMERAL` asks for process-scoped model keys. Needs `e2ee` and v4. At least one model report must verify; others are skipped. |
| `ohttp` | Encrypt supported HTTP exchanges to the Gateway. Defaults to `false` and requires Ed25519. |
| `attestationTtl` | How long verified deployments can be reused. Defaults to one hour. `Duration.ZERO` verifies each request. |
| `responseTtl` | How long a completed response can be verified. Defaults to one hour. `Duration.ZERO` disables retention. |
| `acceptedTcbStatuses`, `gatewayAcceptedTcbStatuses` | The TCB statuses accepted of model and Gateway hardware. |
| `requireGpuEvidence` | Refuse a model report without NVIDIA evidence. |
| `modelDeploymentVerifier`, `gatewayDeploymentVerifier` | Check the measured deployment of each model report, or of the Gateway. Throw to reject it. |
| `deploymentPolicy` | Check the requested model and its measured deployment. Throw to reject it. |
| `transport` | The network path. Defaults to `UrlConnectionTransport()`. [OkHttp](./verification-guide.md#use-okhttp) is a separate library. One of your own can [keep collateral between launches](./verification-guide.md#retention-and-lifecycle). |
| `verifierLimits` | Limits on each verifier call. |

Gateway TLS binding is enabled by default. For a proxy that terminates TLS or an
HTTP endpoint, set `tlsBinding` to `false`. [Verification guide](./verification-guide.md)

The other classes take `transport` and `verifierLimits` as one `SdkEnvironment`. On Android it also needs the engine,
which `SdkEnvironment(context, …)` from `ai.near.inference.android` supplies:

```kotlin
val environment = SdkEnvironment(context)
```

It takes the same settings as the core constructor and is the same as
`SdkEnvironment(verifierEngine = AndroidVerifierEngine.create(context))`; the engine is one per
process. From Java it is `InferenceClients.createEnvironment(context)`.

A call to a model waits two minutes for the reply to begin, and then for each next piece of it. The other SDKs have no such limit.
To wait longer, wrap the transport and change `TransportRequest.timeout`. Connecting is limited to 15 seconds.

## Deployments and receipts

**Before inference.** `client.verify(model)` returns `gateway`, `models`, and `verifiedAt`.
Every returned model report must verify. Models without NEAR model attestation use Gateway-only
verification. Model E2EE and model deployment policies require verified model evidence.
The verified Gateway and model attestations expose their original decoded reports in `report`.
Pass `forceRefresh = true` to verify the Gateway and the model again.

**After inference.** `client.verifyResponse` takes what a call returned, or an ID.
It verifies the signature over the original request and response bytes. Collect a stream to its
end first. Chat ends with `[DONE]`, Messages with `message_stop`, and Responses with
`response.completed`, `response.incomplete`, `response.failed`, or `[DONE]`. Chat and Responses
also accept the end of the body after a valid response ID. A stream you leave early has no receipt.

`VerifiedCompletionResult` contains `id`, `signature`, `signatureKind`, `attestation`, and `attestations`.

- `provider_tee` — `attestation` is the report used to select the request key. `attestations` contains every verified report sharing its signer.
- `gateway` — `attestation` contains the verified Gateway report. `attestations` is empty.

Use `client.clearResponseCache()` to discard retained responses.

## Standalone verification

Use `AttestationClient(apiKey, baseUrl, headers, environment)` when managing evidence and signed bytes
yourself. Use the same signing algorithm for evidence and signature lookups.

1. `fetchModelMetadata(model)` reports attestation support. `fetchGatewayAttestation(signingAlgorithm, signingAddress, tlsBinding)` returns `attestation` and `clientBinding`. `fetchModelAttestations(model, keyMode, signingAlgorithm, signingAddress)` returns `attestations` and `clientBinding`.
2. Pass each report and its matching `clientBinding` to `verifyGatewayAttestation` or `verifyModelAttestation` on an `AttestationVerifier(environment)`. The `VerifiedAttestation` they return includes the signer, TCB status, and measured deployment.
3. After inference, call `fetchCompletionSignature(id, signingAlgorithm)`. For `provider_tee`, `signature.modelAttestations(models)` selects verified reports with the same signing algorithm and address.
4. Call `verifyModelResponse(request, response, signature)` or `verifyGatewayResponse(request, response, signature)` on the corresponding verified attestation. Each throws if verification fails. For E2EE, supply the encrypted wire bytes. To check a long stream without keeping it, pass SHA-256 digests to `verifyModelResponseDigests` or `verifyGatewayResponseDigests`.

An ML-DSA receipt covers more: pass `context` (the prepared request's `responseContext`) to `verifyModelResponse`, or `responseId` to
`verifyGatewayResponse`. The digest forms refuse an ML-DSA signer.

Signature lookup requires a bearer credential with access to the completion.
The SDK's transports follow no redirects.
[Manual workflow](./verification-guide.md#manual-verification)

The SDK's CPU and GPU verifiers also work on their own, each made by `default(…)` with an
`environment` (`createDefault` from Java):

| Verifier | Evidence |
| --- | --- |
| `intel(quoteHex)` | Intel TDX quote |
| `AmdCpuVerifier.verify(report)` | AMD SEV-SNP report and embedded certificates |
| `NvidiaGpuVerifier.verify(payload)` | NVIDIA GPU evidence |

Called as a function, `intel(quoteHex)` or `amd(report)`, a CPU verifier returns what the evidence says and
**applies no policy**: refuse a result with `debugEnabled`, and a `tcbStatus` you don't accept. `verify(report)`
returns the claims that the verifier core's deployment check takes.

A function of your own can stand in front of them. Pass `cpu = CpuVerifiers(intel, amd)` or
`gpu = GpuVerifiers(nvidia)` to the verification functions or to a client, which also takes `gatewayCpu`:

- `IntelCpuVerifier { quoteHex -> … }` and `AmdCpuVerifier { report -> … }` return a `QuoteVerificationResult`
  or an `SnpReportVerificationResult`. Only the SDK makes these, so a function returns what one of the SDK's
  verifiers gave it. The policy, the nonce, the signer and the deployment are then checked as always. A
  `NearAIException` it throws is passed on; any other exception is `quote.verification_failed`.
- `NvidiaGpuVerifier { payload -> … }` returns nothing, so **it is believed**: when it returns, `gpuEvidence` is
  `VERIFIED`, whatever it did. Return only with NVIDIA's positive verdict for exactly that payload.

Verifiers of your own can't be combined with `collateral` (`input.invalid`).

To ask NVIDIA yourself, beside the check, hand `verifyModelAttestation` a copy of the report without its
`nvidiaPayload`. `gpuEvidence` is then `NOT_PROVIDED`. You owe two checks: that the evidence's `nonce` is your
request's, and `NvidiaGpuVerifier` on exactly that payload before you treat the GPU as verified.

### Which release is running

Verification shows a genuine enclave and what it measured,
not that NEAR AI published that release. Use a [deployment policy](./verification-guide.md#configure-verification-and-deployment-policies)
to restrict what you accept.

### Verify an attestation with caller-supplied collateral

By default, the SDK fetches the collateral it needs. To supply it yourself, pass
`collateral` a `ModelCollateral(cpu, gpu, composeManager)` for a model or an `IntelTdxCollateral` for the Gateway.
When you supply collateral, verification fails if a required input is missing
or incompatible. The SDK will not fetch a replacement.

See the [model attestation example](../../examples/example-kotlin/src/main/kotlin/gateway/VerifyModelAttestation.kt).

`modelCollateralParams` on `AttestationVerifier` returns separate lookup parameters for the model and any Compose Manager. `modelCpuCollateralParams` skips the manager quote. Both read unverified evidence without making network requests.

- **Intel TDX** — For quotes with an embedded PCK chain, the parameters are the FMSPC and CA type. Keep the original PCS response bodies and issuer-chain headers. If the quote omits the chain, supply the PCK certificate separately.
- **AMD SEV-SNP** — For model reports, supply `CpuCollateral.Amd(SnpCollateral(crl, vcek, chain))`. Always include the CRL. Add the VCEK and signing chain only when the report lacks certificates. Use the raw response bytes from the returned AMD KDS paths.
- **NVIDIA** — Keep each NRAS request body with its signed verdict because reports can share a nonce. Supply independently trusted public keys. The SDK checks the signature, issuer, validity period, nonce and verdict.
- **Compose Manager** — The report already contains the manager's quote and action log. Omitting `composeManager` skips this check even when the report includes the evidence. `verified.deployment.composeManager` is then `null`.

## Encryption and transport

- `PreparedE2eeChatRequest.prepare(request, key)` returns an encrypted `request` and its matching `decryptJson` and `decryptSse` methods. The key comes from `e2eeModelKey()` on a verified model attestation.
- `PreparedE2eeChatRequest.prepareV4(request, key)` encrypts the full JSON payload for Chat, text completions, embeddings, rerank, score, and image generation.
- `verifyOhttpKeyConfig` on a verified Gateway attestation authenticates the Gateway key configuration. Pass the result to `OhttpTransport`.
- `PinnedTransport(base, spkiSha256)` pins an HTTPS transport to a single verified SPKI fingerprint. `PinnedTransport(base, spkiFingerprint)` takes the fingerprint as verification returns it, 64 hex digits; anything else throws `input.invalid`, so no input gives a transport without a pin.
- `UrlConnectionTransport` is the default transport. `HttpTransport` is the interface for your own.

## Image build provenance

`verifyDeploymentImageProvenance(appCompose, policies)` on `ImageProvenanceVerifier` checks the
digest-pinned images in a verified `appCompose` against the required image policies.
`ImageProvenancePolicy` identifies a build repository and workflow and can restrict its source
ref, commit, or signing identity.

`verifyComposeManagerDeploymentImageProvenance` checks images from the recorded
Compose file and the Compose Manager startup image. Pass the measured deployment,
image policies, and `composeManagerImagePolicy`. Use `composeFile` to
select a specific file and `composeRepository` to select its repository.

For a single digest, `fetchImageProvenance` retrieves the Sigstore bundles and
`verifyImageProvenance` returns the verified build identity. In `ProvenanceOptions`,
use `gitHubToken` for GitHub, `gitHubApiUrl` for a compatible backend, or `trustedRoot` for a newer
Sigstore root than the one in the SDK. `SdkEnvironment.sigstoreRootUpdates` keeps that root up to date instead;
`trustedRootSource` and `isTrustedRootStale` of the result say which root was used.
[Compose Manager example](./verification-guide.md#images-deployed-by-compose-manager)

## Errors

Every failure of these classes is a `NearAIException`, except cancellation, which is Kotlin's
`CancellationException`. `code` identifies the failure, `details` provides its context, and
`isRetryable` indicates whether retrying the operation may succeed. Nothing was
decided about the evidence, as with an unreachable service or a device without a usable WebView, when
`verifierFailure` is set or `code` is `VERIFIER_ENGINE_UNAVAILABLE`, `QUOTE_COLLATERAL_UNAVAILABLE` or
`GPU_NRAS_REQUEST_FAILED`, or `details["trusted_root"]` is `withdrawn`. Treat it as not verified, and don't report it as refused. `engineUnavailableReason` says why
the engine can't run.
