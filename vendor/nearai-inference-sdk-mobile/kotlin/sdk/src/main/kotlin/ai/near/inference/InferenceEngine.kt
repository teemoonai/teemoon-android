// Ported from nearai/inference-sdk go/client.go and go/retry.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Entropy
import ai.near.inference.crypto.Hex
import ai.near.inference.json.GoJson
import ai.near.inference.json.GoStruct
import ai.near.inference.json.JsonValue
import ai.near.inference.json.Utf8
import ai.near.inference.verifier.TcbStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

internal class InferenceConfig(
    var apiKey: String?,
    var baseUrl: String,
    var headers: HttpHeaders = HttpHeaders(),
    var maxRetries: Int = 0,
    var signingAlgorithm: SigningAlgorithm = SigningAlgorithm.ED25519,
    var e2ee: Boolean = false,
    var e2eeVersion: E2eeVersion = E2eeVersion.V4,
    var modelKeyMode: E2eeKeyMode? = null,
    var ohttp: Boolean = false,
    var tlsBinding: Boolean = true,
    var attestationTtl: Duration = 1.hours,
    var responseTtl: Duration = 1.hours,
    var maxResponseBytes: Int = 16 shl 20,
    var gatewayAcceptedTcbStatuses: List<TcbStatus>? = null,
    var gatewayDeploymentVerifier: DeploymentVerifier? = null,
    var gatewayCpu: CpuVerifiers = CpuVerifiers(),
    var modelAcceptedTcbStatuses: List<TcbStatus>? = null,
    var requireGpuEvidence: Boolean = false,
    var modelDeploymentVerifier: DeploymentVerifier? = null,
    var modelCpu: CpuVerifiers = CpuVerifiers(),
    var modelGpu: GpuVerifiers = GpuVerifiers(),
    var deploymentPolicy: (suspend (model: String, deployment: MeasuredDeployment) -> Unit)? = null,
)

internal class InferenceSession(
    val gateway: VerifiedAttestation,
    val models: List<VerifiedAttestation>,
    val selectedIndex: Int?,
    val retiredKeys: List<String>,
    val transport: HttpTransport,
    val api: AttestationClient,
    val verifiedAt: Instant,
    pin: ByteArray?,
) {
    private val pinBytes = pin?.copyOf()

    val pin: ByteArray? get() = pinBytes?.copyOf()

    val selected: VerifiedAttestation? get() = selectedIndex?.let { models[it] }
}

internal class InferenceReply(val status: Int, val headers: HttpHeaders, val peerSpkiSha256: ByteArray?, val body: Body) {
    sealed class Body {
        class Complete(val bytes: ByteArray) : Body()

        class Events(val reader: InferenceEventReader) : Body()
    }
}

internal enum class InferenceEndpoint(val path: String) {
    CHAT_COMPLETIONS("chat/completions"),
    RESPONSES("responses"),
    MESSAGES("messages"),

    COMPLETIONS("completions"),
    RERANK("rerank"),
    SCORE("score"),
    EMBEDDINGS("embeddings"),
    IMAGES("images/generations"),
    ;

    val gatewayOnly: Boolean get() = this != CHAT_COMPLETIONS && !isList

    val isList: Boolean get() = this == EMBEDDINGS || this == IMAGES

    /** With ML-DSA and no encryption the reply's ID is in the Inference-Id header. */
    val carriesIdInHeader: Boolean get() = this == RERANK || this == SCORE || isList

    val replySizeFactor: Int get() = if (isList) 4 else 1

    val postQuantumOnly: Boolean get() = this == COMPLETIONS || this == RERANK || this == SCORE
}

internal class TransientSend(val underlying: Throwable) : Exception("a transient failure of the send", underlying)

internal class InferenceEngine private constructor(
    val config: InferenceConfig,
    val environment: SdkEnvironment,
    val verifier: AttestationVerifier,
    @get:JvmSynthetic val entropy: Entropy,
    private val random: () -> Double,
    val choose: (Int) -> Int,
) {
    class ResponseRecord(
        var request: ByteArray? = null,
        var response: ByteArray? = null,
        var session: InferenceSession? = null,
        val invalidStream: Boolean = false,
        val gatewayOnly: Boolean = false,
        var sealed: SealedReceipt? = null,
    ) {
        var expires = 0L
        var verifying: SharedFlight<VerifiedCompletionResult>? = null
    }

    class Snapshot(
        val sessions: Map<String, InferenceSession>, val pending: Int, val responses: List<String>, val active: Int, val flights: Int,
        val streams: Int, val pruning: Boolean,
    )

    class SessionEntry(val session: InferenceSession, val expires: Long)

    val api: AttestationClient
    val clock: SdkClock get() = environment.clock

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Guards everything below. The other half of the engine, in SealedTransport, takes it too. */
    val lock = Any()
    val sessions = HashMap<String, SessionEntry>()
    private val pending = HashMap<String, SharedFlight<InferenceSession>>()
    val responses = HashMap<String, ResponseRecord>()
    var responseGeneration = 0L
        private set
    var closed = false
        private set
    val evidence = HashMap<String, ModelEvidence>()
    val attesting = HashMap<String, SharedFlight<ModelKeyCandidate>>()
    val reserved = HashMap<String, IdReservation>()
    private val active = HashSet<Job>()
    val flights = HashSet<SharedFlight<*>>()
    private val streams = HashSet<InferenceEventReader>()
    private var pruner: Job? = null
    private var prunerDeadline: Long? = null

    init {
        if (config.maxRetries < 0) throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "MaxRetries")
        if (config.signingAlgorithm.isPostQuantum && (config.ohttp || config.e2eeVersion != E2eeVersion.V4)) {
            throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "signingAlgorithm")
        }
        if (config.ohttp && config.signingAlgorithm != SigningAlgorithm.ED25519) throw NearAIException(ErrorCode.API_INVALID_INPUT)
        if (config.modelKeyMode != null && (!config.e2ee || config.e2eeVersion != E2eeVersion.V4)) throw NearAIException(ErrorCode.API_INVALID_INPUT)
        if (config.attestationTtl.isNegative() || config.responseTtl.isNegative() || config.maxResponseBytes < 0) {
            throw NearAIException(ErrorCode.API_INVALID_INPUT)
        }
        api = AttestationClient.withEntropy(config.apiKey, config.baseUrl, config.headers, environment, entropy)
    }

    val baseUrl: String get() = api.base.dropLast(1)

    suspend fun <T> run(discard: ((T) -> Unit)? = null, operation: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        val outcome = CompletableDeferred<Result<T>>()
        val job = synchronized(lock) {
            if (closed) throw closedError()
            val job = scope.launch {
                outcome.complete(
                    try {
                        Result.success(operation())
                    } catch (e: Throwable) {
                        Result.failure(e)
                    },
                )
            }
            active += job
            job
        }
        job.invokeOnCompletion { cause -> outcome.complete(Result.failure(cause ?: CancellationException("the operation never ran"))) }
        val result = try {
            outcome.await()
        } catch (e: CancellationException) {
            job.cancel()
            if (discard != null) {
                @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                outcome.invokeOnCompletion { outcome.getCompleted().getOrNull()?.let(discard) }
            }
            throw e
        } finally {
            synchronized(lock) { active -= job }
        }
        val error = result.exceptionOrNull() ?: return result.getOrThrow()
        when (error) {
            is CancellationException -> {
                currentCoroutineContext().ensureActive()
                if (isClosed) throw closedError()
                // The transport cancelled itself, not the caller. Report a failed transport.
                throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "cancelled"), isRetryable = true, cause = error)
            }
            is NearAIException -> throw error
            is Exception -> {
                currentCoroutineContext().ensureActive()
                throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, isRetryable = true, cause = error)
            }
            else -> throw error
        }
    }

    suspend fun close() {
        for (job in shutDown()) job.join()
    }

    fun shutDown(): List<Job> {
        val readers: List<InferenceEventReader>
        synchronized(lock) {
            closed = true
            sessions.clear()
            responses.clear()
            pending.clear()
            evidence.clear()
            attesting.clear()
            reserved.clear()
            readers = streams.toList()
            streams.clear()
            pruner = null
            prunerDeadline = null
        }
        for (reader in readers) reader.abort(closedError())
        val jobs = scope.coroutineContext[Job]!!.children.toList()
        for (job in jobs) job.cancel()
        return jobs
    }

    val isClosed: Boolean get() = synchronized(lock) { closed }

    suspend fun ensureOpen() {
        currentCoroutineContext().ensureActive()
        if (isClosed) throw closedError()
    }

    fun prune(now: Long) {
        sessions.values.removeIf { now >= it.expires }
        responses.values.removeIf { now >= it.expires }
        evidence.values.removeIf { now >= it.expires }
    }

    fun schedulePrune() {
        if (closed) return
        val earliest = (sessions.values.map { it.expires } + responses.values.map { it.expires } + evidence.values.map { it.expires }).minOrNull() ?: return
        val deadline = prunerDeadline
        if (deadline != null && pruner != null && deadline <= earliest) return
        pruner?.cancel()
        prunerDeadline = earliest
        pruner = scope.launch {
            clock.awaitMonotonic(earliest)
            synchronized(lock) {
                if (prunerDeadline != earliest) return@launch
                pruner = null
                prunerDeadline = null
                prune(clock.monotonicNanos())
                schedulePrune()
            }
        }
    }

    suspend fun verify(model: String, forceRefresh: Boolean): AttestationVerificationResult {
        if (seals) {
            checkName(model)
            return run { verifySealed(model, forceRefresh) }
        }
        val session = run { session(model, forceRefresh) }
        return AttestationVerificationResult.of(session.gateway, session.models, session.verifiedAt)
    }

    private fun checkName(model: String) {
        if (model.isEmpty() || model == "." || model == "..") throw NearAIException(ErrorCode.API_INVALID_INPUT)
    }

    suspend fun session(model: String, forceRefresh: Boolean = false): InferenceSession {
        checkName(model)
        return sessionFor(model, forceRefresh)
    }

    fun sessionDeadline(): Long = clock.monotonicNanos() + environment.timeouts.session.inWholeNanoseconds

    /** The session cached under a model's name, or under the empty key, which holds the Gateway alone. */
    suspend fun sessionFor(model: String, forceRefresh: Boolean): InferenceSession {
        currentCoroutineContext().ensureActive()
        val flight: SharedFlight<InferenceSession> = synchronized(lock) {
            if (closed) throw closedError()
            if (!forceRefresh) sessions[model]?.let { if (clock.monotonicNanos() < it.expires) return it.session }
            pending[model]?.let { if (it.join()) return@synchronized it }
            val flight = SharedFlight<InferenceSession>()
            flight.join()
            pending[model] = flight
            flights += flight
            val deadline = sessionDeadline()
            flight.start(scope, work = { budgeted(deadline) { createSession(model) } }) { result ->
                synchronized(lock) {
                    flights -= flight
                    if (pending[model] === flight) pending.remove(model)
                    // Keep only complete, successful sessions of an open client.
                    val session = result.getOrNull()
                    if (session != null && !closed && !flight.isAbandoned && config.attestationTtl.isPositive()) {
                        val now = clock.monotonicNanos()
                        prune(now)
                        sessions[model] = SessionEntry(session, now + config.attestationTtl.inWholeNanoseconds)
                        schedulePrune()
                    }
                }
            }
            flight
        }
        return flight.wait {
            synchronized(lock) { if (pending[model] === flight) pending.remove(model) }
        }
    }

    suspend fun <T> budgeted(deadline: Long, operation: suspend () -> T): T =
        try {
            withBudget(clock, deadline, scope, operation)
        } catch (e: BudgetExceeded) {
            throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "timeout"), isRetryable = true)
        } catch (e: BudgetScopeCancelled) {
            throw CancellationException("the client closed", e)
        }

    suspend fun createSession(model: String): InferenceSession {
        val algorithm = config.signingAlgorithm
        val fetched = api.fetchGatewayAttestation(signingAlgorithm = algorithm, tlsBinding = config.tlsBinding)
        val gateway = verifier.verifyGatewayAttestation(
            fetched.attestation, fetched.clientBinding,
            acceptedTcbStatuses = config.gatewayAcceptedTcbStatuses ?: AttestationVerifier.DEFAULT_ACCEPTED_TCB_STATUSES,
            cpu = config.gatewayCpu, deploymentVerifier = config.gatewayDeploymentVerifier,
        )
        if (gateway.signer.signingAlgorithm != algorithm) throw NearAIException(ErrorCode.SIGNATURE_SIGNER_MISMATCH)

        var pinned: HttpTransport = environment.transport
        var sessionApi = api
        var pin: ByteArray? = null
        if (config.tlsBinding) {
            val bytes = gateway.spkiFingerprint?.let(Hex::decode) ?: throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_REQUIRED)
            if (bytes.size != 32) throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "spkiSha256")
            pin = bytes
            pinned = PinnedTransport(environment.transport, bytes)
            val e = environment
            val pinnedEnvironment = SdkEnvironment(pinned, e.clock, e.timeouts, e.caches, e.verifierLimits, e.verifierEngine)
            sessionApi = AttestationClient.withEntropy(config.apiKey, config.baseUrl, config.headers, pinnedEnvironment, entropy)
        }
        var transport = pinned
        if (config.ohttp) {
            val attestation = fetched.ohttpAttestation ?: throw NearAIException(ErrorCode.OHTTP_ATTESTATION_REQUIRED)
            val keyConfig = gateway.verifyOhttpKeyConfig(attestation)
            transport = OhttpTransport.withEntropy(keyConfig.bytes, baseUrl, pinned, api.headers.map { it.first }, entropy)
        }

        // With ML-DSA and no encryption only the Gateway is verified, so a setting about the model cannot be met.
        if (algorithm.isPostQuantum) {
            val aboutTheModel = config.deploymentPolicy != null || config.modelDeploymentVerifier != null || config.modelAcceptedTcbStatuses != null ||
                config.requireGpuEvidence
            if (model.isNotEmpty() && aboutTheModel) throw NearAIException(ErrorCode.POLICY_MODEL_ATTESTATION_REQUIRED)
            return InferenceSession(gateway, emptyList(), null, emptyList(), transport, sessionApi, clock.now(), pin)
        }

        val models = ArrayList<VerifiedAttestation>()
        val policy = config.deploymentPolicy
        val original = config.modelDeploymentVerifier
        val deploymentVerifier = modelDeploymentVerifier(model)
        val reports: FetchedModelAttestations? = coroutineScope {
            val fetching = async {
                try {
                    Result.success(sessionApi.fetchModelAttestations(model, keyMode = config.modelKeyMode, signingAlgorithm = algorithm))
                } catch (e: Throwable) {
                    Result.failure(e)
                }
            }
            try {
                val metadata = sessionApi.fetchModelMetadata(model)
                if (metadata.supportsNearModelAttestation) fetching.await().getOrThrow() else null
            } finally {
                fetching.cancel()
            }
        }
        if (reports != null) {
            if (reports.attestations.isEmpty()) throw NearAIException(ErrorCode.POLICY_MODEL_ATTESTATION_REQUIRED)
            val ephemeral = config.modelKeyMode == E2eeKeyMode.EPHEMERAL
            val outcomes = inOrder(reports.attestations, REPORTS_VERIFIED_AT_ONCE, stopAtFailure = !ephemeral) { report ->
                verifier.verifyModelAttestation(
                    report, reports.clientBinding,
                    acceptedTcbStatuses = config.modelAcceptedTcbStatuses ?: AttestationVerifier.DEFAULT_ACCEPTED_TCB_STATUSES,
                    requireGpuEvidence = config.requireGpuEvidence, cpu = config.modelCpu, gpu = config.modelGpu, deploymentVerifier = deploymentVerifier,
                )
            }
            currentCoroutineContext().ensureActive()
            var first: Throwable? = null
            for (outcome in outcomes) {
                val verified = outcome.getOrNull()
                if (verified != null) {
                    models += verified
                    continue
                }
                val e = outcome.exceptionOrNull()!!
                if (e is CancellationException || e !is Exception) throw e
                // Default mode needs every report to verify. Ephemeral mode needs one.
                if (!ephemeral) throw e
                if (first == null) first = e
            }
            if (models.isEmpty()) throw first ?: NearAIException(ErrorCode.POLICY_MODEL_ATTESTATION_REQUIRED)
        } else if (config.e2ee || policy != null || original != null || config.modelAcceptedTcbStatuses != null || config.requireGpuEvidence) {
            throw NearAIException(ErrorCode.POLICY_MODEL_ATTESTATION_REQUIRED)
        }
        val selected = selectModelAttestation(models, emptyList())
        if (models.isNotEmpty() && selected == null) throw NearAIException(ErrorCode.E2EE_MODEL_PUBLIC_KEY_REQUIRED)
        return InferenceSession(gateway, models, selected, emptyList(), transport, sessionApi, clock.now(), pin)
    }

    fun modelDeploymentVerifier(model: String): DeploymentVerifier? {
        val policy = config.deploymentPolicy
        val original = config.modelDeploymentVerifier
        if (policy == null) return original
        return DeploymentVerifier { deployment ->
            original?.verify(deployment)
            policy(model, deployment)
        }
    }

    private fun selectModelAttestation(models: List<VerifiedAttestation>, retired: List<String>): Int? {
        val eligible = models.indices.filter { i ->
            val key = models[i].signingPublicKey
            models[i].signer.signingAlgorithm == config.signingAlgorithm && !key.isNullOrEmpty() && retired.none { Hex.same(it, key) }
        }
        if (eligible.isEmpty()) return null
        if (config.modelKeyMode == E2eeKeyMode.EPHEMERAL && eligible.size > 1) return eligible[choose(eligible.size).coerceIn(0, eligible.size - 1)]
        return eligible[0]
    }

    private fun retireSelectedKey(model: String, session: InferenceSession) {
        val key = session.selected?.signingPublicKey ?: return
        synchronized(lock) {
            val current = sessions[model] ?: return
            if (current.session !== session) return
            val retired = session.retiredKeys + key
            val next = selectModelAttestation(session.models, retired)
            if (next == null) {
                sessions.remove(model)
                return
            }
            sessions[model] = SessionEntry(
                InferenceSession(session.gateway, session.models, next, retired, session.transport, session.api, session.verifiedAt, session.pin),
                current.expires,
            )
        }
    }

    suspend fun <R> retrying(count: Int, head: (R) -> Pair<Int, HttpHeaders>, discard: (R) -> Unit, send: suspend () -> R): R {
        if (count < 0) throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "MaxRetries")
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (isClosed) throw closedError()
            var response: Result<R>? = null
            var failure: Throwable? = null
            var decision: RetryDecision = RetryDecision.No
            try {
                val r = send()
                response = Result.success(r)
                val (status, headers) = head(r)
                decision = responseRetryDelay(status, headers, clock.now())
            } catch (e: TransientSend) {
                failure = e.underlying
                decision = RetryDecision.Backoff
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
                relayStatus(e)?.let { decision = responseRetryDelay(it.status, it.headers, clock.now()) }
            }
            if (decision == RetryDecision.No || attempt >= count) {
                if (failure != null) throw failure
                return response!!.getOrThrow()
            }
            response?.let { discard(it.getOrThrow()) }
            val delay = (decision as? RetryDecision.After)?.delay ?: backoffDelay(attempt, random())
            clock.delay(delay)
            attempt++
        }
    }

    suspend fun roundTrip(request: TransportRequest, maxRetries: Int? = null): InferenceReply {
        val generation = synchronized(lock) { responseGeneration }
        val endpoint = endpointOf(request.url)
        var body = request.body
        if (request.method != "POST" || endpoint == null || body == null) throw NearAIException(ErrorCode.API_INVALID_INPUT)
        if (endpoint.gatewayOnly && config.e2ee && !(seals && endpoint.carriesIdInHeader)) {
            throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "expected", "Gateway Responses or Messages with field-level E2EE disabled")
        }
        val parsed = GoJson.parseObject(body) ?: throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
        if (endpoint.isList) {
            // Before anything is fetched. Field encryption has no form for these, and they take no ephemeral classical key.
            val unsealable = config.e2ee && (config.e2eeVersion != E2eeVersion.V4 || (!seals && config.modelKeyMode != null))
            if (parsed["stream"] == JsonValue.Bool(true) || unsealable) {
                throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "expected", "non-streaming ${endpoint.path} with E2EE disabled or v4")
            }
            // The sealed ML-DSA envelope has no stream flag on these routes.
            if (seals && parsed["stream"] == JsonValue.Bool(false)) {
                parsed.fields.remove("stream")
                body = GoJson.encode(parsed)
            }
        }
        val sent: ByteArray = body
        val model = parsed["model"]?.stringOrNull
        if (model.isNullOrEmpty()) throw NearAIException(ErrorCode.API_INVALID_INPUT)
        val count = maxRetries ?: config.maxRetries
        return run(discard = ::discard) {
            retrying(count, head = { it.status to it.headers }, discard = ::discard) {
                if (seals) sendSealed(request, model, sent, endpoint, generation) else sendCompletion(request, model, sent, endpoint, generation)
            }
        }
    }

    private fun discard(reply: InferenceReply) {
        (reply.body as? InferenceReply.Body.Events)?.reader?.close()
    }

    private fun endpointOf(url: String): InferenceEndpoint? {
        if (url.contains('#')) return null
        val postQuantum = config.signingAlgorithm.isPostQuantum
        // An ML-DSA request goes out exactly as verified, so a query is refused.
        val text = if (postQuantum) url else url.substringBefore('?')
        return InferenceEndpoint.entries.firstOrNull { text == api.base + it.path && (postQuantum || !it.postQuantumOnly) }
    }

    fun requestHeaders(request: HttpHeaders, messages: Boolean): HttpHeaders {
        var h = api.headers
        val seen = HashSet<String>()
        for ((rawName, value) in request) {
            val name = AttestationClient.canonicalName(rawName)
            if (seen.add(name)) h = h.without(name)
            h = h.adding(name, value)
        }
        val authorization = api.headers["Authorization"]
        h = if (!authorization.isNullOrEmpty()) h.with("Authorization", authorization) else h.without("Authorization")
        if (!config.apiKey.isNullOrEmpty()) h = h.without("Api-Key")
        for (name in PreparedE2eeChatRequest.E2EE_HEADERS) h = h.without(name)
        if (messages) {
            h = h.without("X-Api-Key")
            val key = api.headers["X-Api-Key"]
            if (!key.isNullOrEmpty()) h = h.with("X-Api-Key", key)
            if (h["Anthropic-Version"].isNullOrEmpty()) h = h.with("Anthropic-Version", "2023-06-01")
        }
        for (name in PreparedE2eeChatRequest.BODY_HEADERS) h = h.without(name)
        return h.without("Host").with("Accept-Encoding", "identity").with("Content-Type", "application/json")
            .with(PreparedE2eeChatRequest.NO_ALIASING_HEADER, "true")
    }

    private suspend fun sendCompletion(
        original: TransportRequest, model: String, body: ByteArray, endpoint: InferenceEndpoint, generation: Long,
    ): InferenceReply {
        val session = session(model)
        val messages = endpoint == InferenceEndpoint.MESSAGES
        var request = TransportRequest(
            "POST", original.url, requestHeaders(original.headers, messages), body, original.timeout, sizeLimit(endpoint),
        )
        var sent = body
        var prepared: PreparedE2eeChatRequest? = null
        val routedKey = session.selected?.signingPublicKey
        if (config.e2ee) {
            val selected = session.selected ?: throw NearAIException(ErrorCode.POLICY_MODEL_ATTESTATION_REQUIRED)
            val key = selected.e2eeModelKey()
            val p = if (endpoint.isList) {
                PreparedE2eeChatRequest.prepareV4(request, key, "/v1/" + endpoint.path, null, clock, entropy)
            } else {
                PreparedE2eeChatRequest.prepare(request, key, config.e2eeVersion, null, clock, entropy)
            }
            prepared = p
            request = p.request
            if (config.modelKeyMode == E2eeKeyMode.EPHEMERAL) request = request.copy(headers = request.headers.with("X-Key-Mode", "ephemeral"))
            sent = request.body ?: ByteArray(0)
        } else if (!routedKey.isNullOrEmpty() && !messages) {
            request = request.copy(headers = request.headers.with("X-Model-Pub-Key", routedKey))
        }
        if (config.signingAlgorithm.isPostQuantum) {
            request = request.copy(headers = request.headers.with("X-Signing-Algo", config.signingAlgorithm.wireName))
        }

        ensureOpen()
        val response = try {
            session.transport.stream(request)
        } catch (e: Exception) {
            throw classifySendError(e)
        }
        try {
            return receive(response, session, model, sent, prepared, endpoint, generation)
        } catch (e: Throwable) {
            response.close()
            throw e
        }
    }

    private suspend fun receive(
        response: TransportStreamingResponse, session: InferenceSession, model: String, sent: ByteArray, prepared: PreparedE2eeChatRequest?,
        endpoint: InferenceEndpoint, generation: Long,
    ): InferenceReply {
        val encoding = response.headers["Content-Encoding"]
        val headerId = config.signingAlgorithm.isPostQuantum && endpoint.carriesIdInHeader
        if (response.status < 200 || response.status >= 300) {
            val body = decodedBody(drain(response), encoding, endpoint)
            response.close()
            if (config.modelKeyMode == E2eeKeyMode.EPHEMERAL && response.status in STALE_KEY_STATUSES) {
                val code = errorCode(body)
                if (code == "stale_model_key" || code == "ephemeral_replica_unavailable") retireSelectedKey(model, session)
            }
            return InferenceReply(response.status, withoutBodyHeaders(response.headers), response.peerSpkiSha256, InferenceReply.Body.Complete(body))
        }
        val mediaType = mediaTypeEssence(response.headers["Content-Type"])
        val streaming = mediaType == "text/event-stream"
        if (endpoint.isList && mediaType != "application/json") throw ListReply.invalid(endpoint)
        if (prepared != null && prepared.isV4) {
            // The reply must have the form the sealed request asked for.
            if (prepared.expectsEventStream != streaming || (!streaming && mediaType != "application/json")) {
                throw NearAIException(ErrorCode.E2EE_DECRYPTION_FAILED)
            }
        }
        val headers = withoutBodyHeaders(response.headers)
        if (streaming && headerId) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
        if (!streaming) {
            val wire = decodedBody(drain(response), encoding, endpoint)
            response.close()
            // A list comes out byte for byte, as the model sealed it.
            val visible = if (prepared == null) wire else if (endpoint.isList) prepared.openV4(wire).bytes else prepared.decryptJson(wire)
            val reply = GoJson.parseObject(visible) ?: throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
            val listId = if (endpoint.isList) ListReply.check(reply, endpoint) else null
            val id = when {
                headerId -> response.headers["Inference-Id"]
                endpoint.isList -> listId
                else -> reply["id"]?.stringOrNull
            }
            if (id.isNullOrEmpty() || Utf8.isBlank(id)) {
                if (!endpoint.isList) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
                if (headerId) throw ListReply.invalid(endpoint)
            }
            if (id != null) register(id, sent, wire, session, endpoint.gatewayOnly, generation)
            return InferenceReply(response.status, headers, response.peerSpkiSha256, InferenceReply.Body.Complete(visible))
        }
        val source = identityStream(response, encoding, endpoint)
        val rules = InferenceStreamRules(endpoint, prepared)
        val reader = InferenceEventReader(
            source, rules, scope,
            finished = { id, wire -> register(id, sent, wire, session, endpoint.gatewayOnly, generation) },
            invalid = { id ->
                try {
                    store(id, generation, ResponseRecord(invalidStream = true))
                } catch (e: NearAIException) {
                }
            },
        )
        return adopt(reader, response.status, headers, response.peerSpkiSha256)
    }

    fun sizeLimit(endpoint: InferenceEndpoint): Int = (config.maxResponseBytes.toLong() * endpoint.replySizeFactor).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    fun decodedBody(body: ByteArray, encoding: String?, endpoint: InferenceEndpoint): ByteArray {
        val out = api.decoded(body, encoding)
        if (out.size > sizeLimit(endpoint)) throw NearAIException(ErrorCode.API_BODY_TOO_LARGE)
        return out
    }

    suspend fun identityStream(response: TransportStreamingResponse, encoding: String?, endpoint: InferenceEndpoint): TransportStreamingResponse {
        if (encoding == null || Hex.foldAscii(Utf8.trimGoSpace(encoding)) != "gzip") return response
        val whole = decodedBody(drain(response), encoding, endpoint)
        response.close()
        return TransportStreamingResponse(response.status, response.headers, flowOf(whole), response.peerSpkiSha256)
    }

    /** Keeps track of a reply's reader, so that closing the client ends it. `ended` runs under the lock when the reader is done. */
    fun adopt(reader: InferenceEventReader, status: Int, headers: HttpHeaders, peer: ByteArray?, ended: () -> Unit = {}): InferenceReply {
        reader.onEnd = {
            synchronized(lock) {
                streams -= reader
                ended()
            }
        }
        val registered = synchronized(lock) {
            if (closed) false else streams.add(reader)
        }
        if (!registered) {
            reader.close()
            throw closedError()
        }
        return InferenceReply(status, headers, peer, InferenceReply.Body.Events(reader))
    }

    val responseCacheGeneration: Long get() = synchronized(lock) { responseGeneration }

    fun clearResponseCache() {
        synchronized(lock) {
            responseGeneration++
            responses.clear()
            reserved.clear()
        }
    }

    fun register(id: String, request: ByteArray, response: ByteArray, session: InferenceSession, gatewayOnly: Boolean, generation: Long) {
        store(id, generation, ResponseRecord(request.copyOf(), response.copyOf(), session, gatewayOnly = gatewayOnly))
    }

    fun store(id: String, generation: Long, record: ResponseRecord, reservation: IdReservation? = null) {
        synchronized(lock) {
            if (closed) throw closedError()
            if (generation != responseGeneration) return
            if (config.responseTtl == Duration.ZERO) return
            val now = clock.monotonicNanos()
            reserved[id]?.let { if (it !== reservation) throw NearAIException(ErrorCode.API_DUPLICATE_COMPLETION_ID) }
            reserved.remove(id)
            responses[id]?.let { if (now < it.expires) throw NearAIException(ErrorCode.API_DUPLICATE_COMPLETION_ID) }
            prune(now)
            record.expires = now + config.responseTtl.inWholeNanoseconds
            responses[id] = record
            schedulePrune()
        }
    }

    suspend fun verifyResponse(id: String): VerifiedCompletionResult {
        if (isClosed) throw NearAIException(ErrorCode.API_COMPLETION_NOT_FOUND)
        return run { sharedVerification(id) }
    }

    private suspend fun sharedVerification(id: String): VerifiedCompletionResult {
        val record: ResponseRecord
        val flight: SharedFlight<VerifiedCompletionResult> = synchronized(lock) {
            record = responses[id]?.takeIf { clock.monotonicNanos() < it.expires } ?: throw NearAIException(ErrorCode.API_COMPLETION_NOT_FOUND)
            if (record.invalidStream) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
            record.verifying?.let { if (it.join()) return@synchronized it }
            val flight = SharedFlight<VerifiedCompletionResult>()
            flight.join()
            record.verifying = flight
            flights += flight
            val session = record.session
            val request = record.request
            val response = record.response
            val gatewayOnly = record.gatewayOnly
            val sealed = record.sealed
            val deadline = sessionDeadline()
            flight.start(scope, work = { 
                budgeted(deadline) {
                    if (sealed != null) verifySealed(id, sealed) else verifyRecord(id, session, request, response, gatewayOnly)
                }
            }) { result ->
                synchronized(lock) {
                    flights -= flight
                    if (responses[id] !== record || record.verifying !== flight) return@synchronized
                    var again = flight.isAbandoned
                    val error = result.exceptionOrNull()
                    if (error is CancellationException) again = true
                    if (error is NearAIException && (error.isRetryable || error.code == ErrorCode.API_COMPLETION_SIGNATURE_UNAVAILABLE)) again = true
                    if (again) {
                        record.verifying = null
                    } else {
                        // Cached outcomes no longer need the captured wire bytes.
                        record.request = null
                        record.response = null
                        record.session = null
                        record.sealed = null
                    }
                }
            }
            flight
        }
        return flight.wait {
            synchronized(lock) { if (responses[id] === record && record.verifying === flight) record.verifying = null }
        }
    }

    private suspend fun verifyRecord(
        id: String, session: InferenceSession?, request: ByteArray?, response: ByteArray?, gatewayOnly: Boolean,
    ): VerifiedCompletionResult {
        if (session == null || request == null || response == null) throw NearAIException(ErrorCode.API_COMPLETION_NOT_FOUND)
        val algorithm = config.signingAlgorithm
        val signature = session.api.fetchCompletionSignature(id, algorithm)
        if (signature.signer.signingAlgorithm != algorithm) throw NearAIException(ErrorCode.SIGNATURE_SIGNER_MISMATCH)
        val gatewayKind = signature.kind == SignatureKind.GATEWAY
        val providerKind = signature.kind == SignatureKind.PROVIDER_TEE
        if (config.modelKeyMode == E2eeKeyMode.EPHEMERAL && !providerKind) throw NearAIException(ErrorCode.SIGNATURE_KIND_MISMATCH)
        if (gatewayOnly && !gatewayKind) throw NearAIException(ErrorCode.SIGNATURE_KIND_MISMATCH)
        val attestation: VerifiedAttestation
        if (gatewayKind) {
            attestation = session.gateway
            attestation.verifyGatewayResponse(request, response, signature, id)
        } else {
            // Another verified signer must not satisfy a request routed to the selected key.
            attestation = session.selected ?: throw NearAIException(ErrorCode.SIGNATURE_KIND_MISMATCH)
            attestation.verifyModelResponse(request, response, signature)
        }
        val attestations = if (providerKind) signature.modelAttestations(session.models) else emptyList()
        return VerifiedCompletionResult.of(id, signature.kind, signature, attestation, attestations)
    }

    val snapshot: Snapshot
        get() = synchronized(lock) {
            Snapshot(
                sessions.mapValues { it.value.session }, pending.size, responses.keys.toList(), active.size, flights.size, streams.size,
                pruner != null,
            )
        }

    companion object {
        private val STALE_KEY_STATUSES = setOf(409, 429, 503)

        const val REPORTS_VERIFIED_AT_ONCE = 4

        suspend fun <I, V> inOrder(items: List<I>, atMost: Int, stopAtFailure: Boolean, work: suspend (I) -> V): List<Result<V>> = coroutineScope {
            val done = Channel<Pair<Int, Result<V>>>(Channel.UNLIMITED)
            val outcomes = HashMap<Int, Result<V>>()
            val jobs = ArrayList<Job>()
            var next = 0
            var running = 0
            var firstFailure = Int.MAX_VALUE
            fun start() {
                while (running < maxOf(atMost, 1) && next < items.size && !(stopAtFailure && next > firstFailure)) {
                    val index = next
                    jobs += launch(start = CoroutineStart.UNDISPATCHED) {
                        val result = try {
                            Result.success(work(items[index]))
                        } catch (e: Throwable) {
                            Result.failure(e)
                        }
                        done.trySend(index to result)
                    }
                    next++
                    running++
                }
            }
            start()
            while (running > 0) {
                val (index, result) = done.receive()
                running--
                outcomes[index] = result
                if (result.isFailure) firstFailure = minOf(firstFailure, index)
                // Later results cannot change the answer once everything before the first failure has ended.
                if (stopAtFailure && firstFailure != Int.MAX_VALUE && (0 until firstFailure).all { it in outcomes }) jobs.forEach { it.cancel() }
                start()
            }
            val ordered = ArrayList<Result<V>>()
            for (index in items.indices) {
                val result = outcomes[index] ?: break
                ordered += result
                if (stopAtFailure && result.isFailure) break
            }
            ordered
        }

        @JvmSynthetic
        // Hidden from Java too: an app must not supply the randomness.
        fun create(
            config: InferenceConfig, environment: SdkEnvironment, verifier: AttestationVerifier, entropy: Entropy = Entropy.system,
            random: () -> Double = { java.util.concurrent.ThreadLocalRandom.current().nextDouble() },
            choose: (Int) -> Int = { java.util.concurrent.ThreadLocalRandom.current().nextInt(it) },
        ): InferenceEngine = InferenceEngine(config, environment, verifier, entropy, random, choose)

        fun closedError(): NearAIException = NearAIException(ErrorCode.API_CLIENT_CLOSED)

        private fun relayStatus(error: Throwable): RelayStatus? {
            var next: Throwable = error
            repeat(8) {
                val current = next
                if (current is RelayStatus) return current
                next = (current as? NearAIException)?.cause ?: return null
            }
            return null
        }

        fun classifySendError(error: Exception): Exception {
            if ((error is NearAIException && !isConnectTimeout(error)) || error is CancellationException) return error
            return if (isTransientSendError(error)) TransientSend(error) else error
        }

        fun mediaTypeEssence(contentType: String?): String = Hex.foldAscii(Utf8.trimGoSpace((contentType ?: "").substringBefore(';')))

        suspend fun drain(response: TransportStreamingResponse): ByteArray {
            val body = ByteArrayOutputStream()
            response.body.collect { body.write(it) }
            return body.toByteArray()
        }

        fun withoutBodyHeaders(headers: HttpHeaders): HttpHeaders {
            var h = headers
            for (name in PreparedE2eeChatRequest.BODY_HEADERS) h = h.without(name)
            return h
        }

        fun errorCode(body: ByteArray): String? {
            var code: String? = null
            val ok = GoStruct.decode(GoJson.read(body), listOf("error")) { _, value ->
                GoStruct.decode(value, listOf("code")) { _, raw -> GoStruct.string(raw) { code = it } }
            }
            return if (ok) code else null
        }
    }
}
