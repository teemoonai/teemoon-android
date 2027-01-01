// Ported from nearai/inference-sdk go/client.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.verifier.TcbStatus
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import java.io.ByteArrayOutputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

public fun interface DeploymentPolicy {
    public suspend fun check(model: String, deployment: MeasuredDeployment)
}

/**
 * Verified inference through NEAR AI's gateway. Close it when finished. `maxRetries` counts extra attempts, and a zero TTL disables
 * its cache.
 */
public class InferenceClient private constructor(@get:JvmSynthetic internal val engine: InferenceEngine) : HttpTransport, AutoCloseable {
    @JvmOverloads
    public constructor(
        apiKey: String? = null,
        e2ee: Boolean = false,
        baseUrl: String = AttestationClient.DEFAULT_BASE_URL,
        headers: HttpHeaders = HttpHeaders(),
        maxRetries: Int = 0,
        e2eeVersion: E2eeVersion = E2eeVersion.V4,
        modelKeyMode: E2eeKeyMode? = null,
        ohttp: Boolean = false,
        signingAlgorithm: SigningAlgorithm = SigningAlgorithm.ED25519,
        tlsBinding: Boolean = true,
        attestationTtl: Duration = 1.hours,
        responseTtl: Duration = 1.hours,
        acceptedTcbStatuses: List<TcbStatus>? = null,
        gatewayAcceptedTcbStatuses: List<TcbStatus>? = null,
        requireGpuEvidence: Boolean = false,
        deploymentPolicy: DeploymentPolicy? = null,
        modelDeploymentVerifier: DeploymentVerifier? = null,
        gatewayDeploymentVerifier: DeploymentVerifier? = null,
        cpu: CpuVerifiers = CpuVerifiers(),
        gpu: GpuVerifiers = GpuVerifiers(),
        gatewayCpu: CpuVerifiers = CpuVerifiers(),
        environment: SdkEnvironment = SdkEnvironment.default,
    ) : this(
        InferenceEngine.create(
            InferenceConfig(
                apiKey = apiKey, baseUrl = baseUrl, headers = headers, maxRetries = maxRetries, signingAlgorithm = signingAlgorithm, e2ee = e2ee,
                e2eeVersion = e2eeVersion, modelKeyMode = modelKeyMode, ohttp = ohttp, tlsBinding = tlsBinding, attestationTtl = attestationTtl,
                responseTtl = responseTtl, gatewayAcceptedTcbStatuses = gatewayAcceptedTcbStatuses?.toList(),
                gatewayDeploymentVerifier = gatewayDeploymentVerifier, gatewayCpu = gatewayCpu, modelCpu = cpu, modelGpu = gpu, modelAcceptedTcbStatuses = acceptedTcbStatuses?.toList(),
                requireGpuEvidence = requireGpuEvidence, modelDeploymentVerifier = modelDeploymentVerifier,
                deploymentPolicy = deploymentPolicy?.let { policy -> { model, deployment -> policy.check(model, deployment) } },
            ),
            environment, AttestationVerifier(environment),
        ),
    )

    public constructor(apiKey: String?, e2ee: Boolean, environment: SdkEnvironment) : this(apiKey = apiKey, e2ee = e2ee, baseUrl = AttestationClient.DEFAULT_BASE_URL, environment = environment)

    public val chat: Chat = Chat.of(engine)

    public val embeddings: Embeddings = Embeddings.of(engine)

    public val images: Images = Images.of(engine)

    public val responses: Responses = Responses.of(engine)

    public val messages: Messages = Messages.of(engine)

    public val baseUrl: String get() = engine.baseUrl

    /** Verifies the gateway and the model now, or returns the live verification that requests already use. */
    @JvmOverloads
    public suspend fun verify(model: String, forceRefresh: Boolean = false): AttestationVerificationResult = engine.verify(model, forceRefresh)

    /** Sends one POST to Chat Completions, Embeddings, Images, Responses, Messages or System One and returns the whole reply. */
    override suspend fun send(request: TransportRequest): TransportResponse = send(request, null)

    public suspend fun send(request: TransportRequest, maxRetries: Int?): TransportResponse {
        val reply = engine.roundTrip(request, maxRetries)
        val body = when (val b = reply.body) {
            is InferenceReply.Body.Complete -> b.bytes
            is InferenceReply.Body.Events -> {
                val out = ByteArrayOutputStream()
                while (true) out.write(b.reader.next() ?: break)
                out.toByteArray()
            }
        }
        return TransportResponse(reply.status, reply.headers, body, reply.peerSpkiSha256)
    }

    /** As `send`, with the body arriving record by record. */
    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = stream(request, null)

    public suspend fun stream(request: TransportRequest, maxRetries: Int?): TransportStreamingResponse {
        val reply = engine.roundTrip(request, maxRetries)
        return when (val b = reply.body) {
            is InferenceReply.Body.Complete -> TransportStreamingResponse(reply.status, reply.headers, flowOf(b.bytes), reply.peerSpkiSha256)
            is InferenceReply.Body.Events -> TransportStreamingResponse(
                reply.status, reply.headers,
                flow {
                    try {
                        while (true) emit(b.reader.next() ?: break)
                    } finally {
                        b.reader.close()
                    }
                },
                reply.peerSpkiSha256, onClose = { b.reader.close() },
            )
        }
    }

    /** Verifies a finished reply's receipt. Read a stream to its end first. */
    public suspend fun verifyResponse(id: String): VerifiedCompletionResult = engine.verifyResponse(id)

    public suspend fun verifyResponse(response: ReceiptIdentifiable): VerifiedCompletionResult {
        val id = response.receiptId
        if (id.isNullOrEmpty()) throw NearAIException(ErrorCode.API_COMPLETION_NOT_FOUND)
        return engine.verifyResponse(id)
    }

    /** Sends one System One decision request. */
    @JvmOverloads
    public suspend fun systemOne(
        model: String, state: JsonNode, questions: Map<String, SystemOneDecisionQuestion>, assets: Map<String, SystemOneImageAsset> = emptyMap(),
        extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null,
    ): SystemOneDecision = engine.systemOne(model, state, questions, assets, extraHeaders, maxRetries)

    /** Releases captured responses. The client stays usable. */
    public fun clearResponseCache() {
        engine.clearResponseCache()
    }

    /** Cancels the client's work and drops its keys and captured bodies. */
    override fun close() {
        engine.shutDown()
    }

    /** As `close`, and waits until all work has ended. */
    public suspend fun closeAndJoin() {
        engine.close()
    }

    override fun toString(): String = "InferenceClient($baseUrl)"

    internal companion object {
        @JvmSynthetic
        internal fun of(engine: InferenceEngine) = InferenceClient(engine)
    }
}
