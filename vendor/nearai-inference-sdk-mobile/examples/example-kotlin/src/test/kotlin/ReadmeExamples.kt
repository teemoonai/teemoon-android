package ai.teemoon.nearai.examples

import ai.teemoon.nearai.AmdCpuVerifier
import ai.teemoon.nearai.AttestationClient
import ai.teemoon.nearai.AttestationVerifier
import ai.teemoon.nearai.ChatMessage
import ai.teemoon.nearai.ComposeManagerImagePolicy
import ai.teemoon.nearai.CpuVerifiers
import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.GpuVerifiers
import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.ImageProvenancePolicy
import ai.teemoon.nearai.ImageProvenanceVerifier
import ai.teemoon.nearai.InferenceClient
import ai.teemoon.nearai.IntelCpuVerifier
import ai.teemoon.nearai.JsonNode
import ai.teemoon.nearai.MessageParam
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.NvidiaGpuVerifier
import ai.teemoon.nearai.PinnedTransport
import ai.teemoon.nearai.PreparedE2eeChatRequest
import ai.teemoon.nearai.RequestPurpose
import ai.teemoon.nearai.SdkEnvironment
import ai.teemoon.nearai.SignatureKind
import ai.teemoon.nearai.SigningAlgorithm
import ai.teemoon.nearai.SystemOneDecisionAnswer
import ai.teemoon.nearai.SystemOneDecisionQuestion
import ai.teemoon.nearai.TransportRequest
import ai.teemoon.nearai.UrlConnectionTransport
import ai.teemoon.nearai.android.InferenceClient
import ai.teemoon.nearai.android.SdkEnvironment
import ai.teemoon.nearai.okhttp.OkHttpTransport
import ai.teemoon.nearai.verifier.EngineUnavailableReason
import ai.teemoon.nearai.verifier.TcbStatus
import ai.teemoon.nearai.verifier.android.AndroidVerifierEngine
import android.content.Context
import kotlin.time.Duration.Companion.seconds
import okhttp3.OkHttpClient

// Every Kotlin block of kotlin/README.md, kotlin/docs/verification-guide.md and kotlin/docs/api-reference.md, line for line, in
// their order, so that they are compiled for Android. ReadmeExamplesTest (kotlin/sdk) holds the documents to this file: change a
// block there and here together. The parameters are the names the text introduces in words. Nothing calls these functions.

/** kotlin/README.md, "Send and verify a Chat completion". */
suspend fun readmeSendAndVerifyAChatCompletion(context: Context, apiKey: String) {
    InferenceClient(context, apiKey, e2ee = true).use { client ->
        val completion = client.chat.completions.create(
            model = "z-ai/glm-5.3-flash",
            messages = listOf(ChatMessage.user("Hello!")),
        )

        // Verify the completion signature before using the answer.
        val verified = client.verifyResponse(completion)
        println("Verified ${verified.signatureKind} response")
        println(completion.choices.firstOrNull()?.message?.content)
    }
}

/** kotlin/docs/verification-guide.md, "The verifier engine". */
suspend fun guideTheVerifierEngine(context: Context) {
    AndroidVerifierEngine.create(context).warmUp()
}

/** kotlin/docs/verification-guide.md, "The verifier engine". */
suspend fun guideTheVerifierEngine2(client: InferenceClient, model: String) {
    try {
        client.verify(model)
    } catch (e: NearAIException) {
        when (e.engineUnavailableReason) {
            EngineUnavailableReason.NO_SANDBOX -> println("Update or enable Android System WebView (${e.details["detail"]})")
            null -> throw e
            else -> println("This device can't run the verifier: ${e.engineUnavailableReason}")
        }
    }
}

/** kotlin/docs/verification-guide.md, "Send and verify a completion". */
suspend fun guideSendAndVerifyACompletion(context: Context, apiKey: String) {
    InferenceClient(context, apiKey, e2ee = true).use { client ->
        val completion = client.chat.completions.create(
            model = "z-ai/glm-5.3-flash",
            messages = listOf(ChatMessage.user("Hello!")),
        )
        val verified = client.verifyResponse(completion)
        println(verified.signatureKind)
        println(completion.choices.firstOrNull()?.message?.content)
    }
}

/** kotlin/docs/verification-guide.md, "Verify a deployment before Chat". */
suspend fun guideVerifyADeploymentBeforeChat(client: InferenceClient) {
    val evidence = client.verify("z-ai/glm-5.3-flash")
    println("Verified at: ${evidence.verifiedAt}")
    println("Gateway TCB: ${evidence.gateway.tcbStatus}")
    evidence.models.forEachIndexed { index, attestation ->
        println("Report ${index + 1} TCB: ${attestation.tcbStatus}")
    }
}

/** kotlin/docs/verification-guide.md, "Use your own request types". */
suspend fun guideUseYourOwnRequestTypes(client: InferenceClient, model: String) {
    val body = JsonNode.obj(
        "model" to JsonNode.of(model),
        "messages" to JsonNode.arr(JsonNode.obj("role" to JsonNode.of("user"), "content" to JsonNode.of("Hello!"))),
    )
    val completion = client.chat.completions.create(body.toBytes())
    client.verifyResponse(completion)
    println(completion.data.decodeToString())
}

/** kotlin/docs/verification-guide.md, "Streaming". */
suspend fun guideStreaming(client: InferenceClient, model: String) {
    val stream = client.chat.completions.stream(model, listOf(ChatMessage.user("Hello!")))
    stream.collect { chunk -> print(chunk.text) }
    val receipt = client.verifyResponse(stream)
    println("\nVerified ${receipt.signatureKind} response")
}

/** kotlin/docs/verification-guide.md, "Messages API". */
suspend fun guideMessagesApi(client: InferenceClient) {
    val message = client.messages.create(
        model = "anthropic/claude-haiku-4-5", maxTokens = 128, messages = listOf(MessageParam.user("Hello")),
    )
    client.verifyResponse(message)
    println(message.text)
}

/** kotlin/docs/verification-guide.md, "Responses API". */
suspend fun guideResponsesApi(client: InferenceClient) {
    val response = client.responses.create(
        model = "z-ai/glm-5.3-flash", input = JsonNode.of("Reply with the word ok."), store = false,
    )
    val receipt = client.verifyResponse(response)
    println("${receipt.signatureKind} ${response.outputText}")
}

/** kotlin/docs/verification-guide.md, "Configure verification and deployment policies". */
suspend fun guideConfigureVerificationAndDeploymentPolicies(context: Context, apiKey: String) {
    val client = InferenceClient(
        context,
        apiKey,
        acceptedTcbStatuses = listOf(TcbStatus.UP_TO_DATE),
        requireGpuEvidence = true,
    )
}

/** kotlin/docs/verification-guide.md, "Configure verification and deployment policies". */
suspend fun guideConfigureVerificationAndDeploymentPolicies2(context: Context, apiKey: String) {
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
}

/** kotlin/docs/verification-guide.md, "Images deployed by Compose Manager". */
suspend fun guideImagesDeployedByComposeManager(context: Context, apiKey: String) {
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
}

/** kotlin/docs/verification-guide.md, "Connect through an application proxy". */
suspend fun guideConnectThroughAnApplicationProxy(context: Context, userToken: String) {
    val client = InferenceClient(
        context,
        apiKey = null,
        e2ee = true,
        baseUrl = "https://api.example.com/v1",
        headers = HttpHeaders.of("Authorization" to "Bearer $userToken"),
        tlsBinding = false,
    )
}

/** kotlin/docs/verification-guide.md, "Configure attestation service URLs". */
suspend fun guideConfigureAttestationServiceUrls(context: Context, apiKey: String) {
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
}

/** kotlin/docs/verification-guide.md, "Encryption and TLS binding". */
suspend fun guideEncryptionAndTlsBinding(context: Context, apiKey: String, okHttpClient: OkHttpClient) {
    val client = InferenceClient(context, apiKey, transport = OkHttpTransport(okHttpClient))
}

/** kotlin/docs/verification-guide.md, "Manual verification": the two blocks are one program. */
suspend fun guideManualVerification(context: Context, apiKey: String, model: String) {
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
            purpose = RequestPurpose.INFERENCE,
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
}

/** kotlin/docs/verification-guide.md, "Handle errors". */
suspend fun guideHandleErrors(client: InferenceClient, model: String) {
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
}

/** kotlin/docs/api-reference.md, "Client setup". */
suspend fun referenceClientSetup(context: Context, apiKey: String) {
    val client = InferenceClient(context, apiKey)
}

/** kotlin/docs/api-reference.md, "Chat Completions". */
suspend fun referenceChatCompletions(client: InferenceClient, model: String) {
    val completion = client.chat.completions.create(model, listOf(ChatMessage.user("Hello")))
    client.verifyResponse(completion)
}

/** kotlin/docs/api-reference.md, "Responses". */
suspend fun referenceResponses(client: InferenceClient, model: String) {
    val response = client.responses.create(model, JsonNode.of("Hello"), store = false)
    client.verifyResponse(response)
    println(response.outputText)
}

/** kotlin/docs/api-reference.md, "Messages". */
suspend fun referenceMessages(client: InferenceClient, model: String) {
    val message = client.messages.create(model, maxTokens = 128, messages = listOf(MessageParam.user("Hello")))
    client.verifyResponse(message)
    println(message.text)
}

/** kotlin/docs/api-reference.md, "System One". */
suspend fun referenceSystemOne(client: InferenceClient, model: String) {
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
}

/** kotlin/docs/api-reference.md, "Client options". */
suspend fun referenceClientOptions(context: Context) {
    val environment = SdkEnvironment(context)
}
