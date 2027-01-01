// Ported from nearai/inference-sdk go/pq_e2ee_v4.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Hex
import ai.near.inference.json.GoJson
import ai.near.inference.json.RawJson
import ai.near.inference.json.Utf8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Collections
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** `keyId` is the SHA-512 of the two keys, which is how a retired replica is remembered. */
internal class ModelKeyCandidate(val attestation: VerifiedAttestation, val keyId: String)

/** `candidates` are in the order this client tries them. Read and written under the engine's lock. */
internal class ModelEvidence(var candidates: List<ModelKeyCandidate>, val retired: MutableSet<String>, val expires: Long)

internal class SealedReceipt(
    val algorithm: SigningAlgorithm, val signing: ByteArray, val text: String, val model: VerifiedAttestation, val gateway: InferenceSession,
)

/** Held by a stream from its first identified event until it ends, so that no other reply takes its ID. Used under the engine's lock. */
internal class IdReservation {
    var id: String? = null
    var ended = false
}

internal const val MAX_EVIDENCED_MODELS = 32

private const val RECEIPT_LOOKUPS = 3
private val RECEIPT_RETRY_STATUSES = setOf(404, 408, 429, 500, 502, 503, 504)
private val CALLER_HEADERS_LEFT_OUT = setOf("Authorization", "Proxy-Authorization", "Api-Key", "X-Api-Key", "Cookie", "Host")

internal val InferenceEngine.seals: Boolean get() = config.e2ee && config.signingAlgorithm.isPostQuantum

/** The empty key holds the Gateway alone. Without TLS binding it is verified for every request. */
internal suspend fun InferenceEngine.gatewaySession(forceRefresh: Boolean): InferenceSession {
    if (config.tlsBinding && config.attestationTtl.isPositive()) return sessionFor("", forceRefresh)
    return budgeted(sessionDeadline()) { createSession("") }
}

internal suspend fun InferenceEngine.verifySealed(model: String, forceRefresh: Boolean): AttestationVerificationResult {
    val gateway = gatewaySession(forceRefresh)
    val key = modelKey(model, gateway, forceRefresh)
    return AttestationVerificationResult.of(gateway.gateway, listOf(key.attestation), clock.now())
}

/** The model key to seal to. One verification at a time fills a model's entry. */
internal suspend fun InferenceEngine.modelKey(model: String, gateway: InferenceSession, forceRefresh: Boolean): ModelKeyCandidate {
    val deadline = sessionDeadline()
    if (config.attestationTtl == Duration.ZERO) return budgeted(deadline) { verifyModelKeys(model, gateway) }.first()
    val flight: SharedFlight<ModelKeyCandidate> = synchronized(lock) {
        if (closed) throw InferenceEngine.closedError()
        if (!forceRefresh) {
            evidence[model]?.let { if (clock.monotonicNanos() < it.expires) it.candidates.firstOrNull()?.let { key -> return key } }
        }
        attesting[model]?.let { if (it.join()) return@synchronized it }
        val retiredBefore = evidence[model]?.retired?.toSet() ?: emptySet()
        val flight = SharedFlight<ModelKeyCandidate>()
        flight.join()
        attesting[model] = flight
        flights += flight
        flight.start(scope, work = { attest(model, gateway, deadline, retiredBefore, flight) }) {
            synchronized(lock) {
                flights -= flight
                if (attesting[model] === flight) attesting.remove(model)
            }
        }
        flight
    }
    return flight.wait {
        synchronized(lock) { if (attesting[model] === flight) attesting.remove(model) }
    }
}

private suspend fun InferenceEngine.attest(
    model: String, gateway: InferenceSession, deadline: Long, retiredBefore: Set<String>, flight: SharedFlight<ModelKeyCandidate>,
): ModelKeyCandidate {
    // The evidence is as old as the question.
    val asked = clock.monotonicNanos()
    val verified = budgeted(deadline) { verifyModelKeys(model, gateway) }
    return synchronized(lock) { keep(model, verified, asked, retiredBefore, flight) }
}

private fun InferenceEngine.keep(
    model: String, verified: List<ModelKeyCandidate>, asked: Long, retiredBefore: Set<String>, flight: SharedFlight<ModelKeyCandidate>,
): ModelKeyCandidate {
    // The reports may be older than a refusal that came meanwhile.
    val retired = HashSet(evidence[model]?.retired ?: emptySet())
    retired -= retiredBefore
    val keys = verified.filter { it.keyId !in retired }
    val first = keys.firstOrNull() ?: throw NearAIException(ErrorCode.API_STALE_MODEL_KEY)
    if (closed || flight.isAbandoned) return first
    prune(clock.monotonicNanos())
    if (model !in evidence && evidence.size >= MAX_EVIDENCED_MODELS) evidence.minByOrNull { it.value.expires }?.let { evidence.remove(it.key) }
    evidence[model] = ModelEvidence(keys, retired, asked + config.attestationTtl.inWholeNanoseconds)
    schedulePrune()
    return first
}

private suspend fun InferenceEngine.verifyModelKeys(model: String, gateway: InferenceSession): List<ModelKeyCandidate> {
    val algorithm = config.signingAlgorithm
    val fetched = try {
        gateway.api.fetchModelAttestations(model, signingAlgorithm = algorithm)
    } catch (e: Exception) {
        dropGateway(gateway, e)
        throw e
    }
    val binding = fetched.clientBinding
    val eligible = fetched.attestations.mapNotNull { report ->
        if (report.signer?.signingAlgorithm != algorithm || report.modelName != model || report.keyMode != E2eeKeyMode.EPHEMERAL.wireName) return@mapNotNull null
        if (!Hex.same(report.nonce, binding.nonce)) return@mapNotNull null
        val encryption = Hex.decode(report.encryptionPublicKey) ?: return@mapNotNull null
        val signing = Hex.decode(report.signingPublicKey) ?: return@mapNotNull null
        report to Hex.encode(Bytes.sha512(encryption, signing))
    }
    val deploymentVerifier = modelDeploymentVerifier(model)
    val outcomes = InferenceEngine.inOrder(eligible, InferenceEngine.REPORTS_VERIFIED_AT_ONCE, stopAtFailure = false) { (report, keyId) ->
        val verified = verifier.verifyModelAttestation(
            report, binding, acceptedTcbStatuses = config.modelAcceptedTcbStatuses ?: AttestationVerifier.DEFAULT_ACCEPTED_TCB_STATUSES,
            requireGpuEvidence = config.requireGpuEvidence, cpu = config.modelCpu, gpu = config.modelGpu, deploymentVerifier = deploymentVerifier,
        )
        ModelKeyCandidate(verified, keyId)
    }
    currentCoroutineContext().ensureActive()
    val keys = ArrayList<ModelKeyCandidate>()
    var rejection: Throwable? = null
    var missingCollateral: Throwable? = null
    for (outcome in outcomes) {
        val e = outcome.exceptionOrNull()
        when {
            e == null -> keys += outcome.getOrThrow()
            e is CancellationException || e !is Exception -> throw e
            // Collateral that may arrive later must not hide a report that was refused.
            e is NearAIException && e.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && e.isRetryable -> missingCollateral = e
            else -> rejection = e
        }
    }
    if (keys.isEmpty()) {
        if (rejection == null && missingCollateral != null) throw missingCollateral
        throw NearAIException(ErrorCode.BINDING_MODEL_PUBLIC_KEY_MISMATCH, cause = rejection)
    }
    // One random order per verification, which failover then follows.
    for (i in 0 until keys.size - 1) Collections.swap(keys, i, i + choose(keys.size - i).coerceIn(0, keys.size - i - 1))
    return keys
}

private fun InferenceEngine.retire(keyId: String, model: String) {
    synchronized(lock) {
        val entry = evidence[model] ?: return
        entry.retired += keyId
        entry.candidates = entry.candidates.filter { it.keyId != keyId }
    }
}

/** A connection that shows another TLS key ends the trust in the Gateway session it came from. */
private fun InferenceEngine.dropGateway(gateway: InferenceSession, error: Throwable) {
    if ((error as? NearAIException)?.code != ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) return
    synchronized(lock) { if (sessions[""]?.session === gateway) sessions.remove("") }
}

internal suspend fun InferenceEngine.sendSealed(
    original: TransportRequest, model: String, body: ByteArray, endpoint: InferenceEndpoint, generation: Long,
): InferenceReply {
    val path = "/v1/" + endpoint.path
    PostQuantumExchange.outline(body, path)
    val gateway = gatewaySession(forceRefresh = false)
    val key = modelKey(model, gateway, forceRefresh = false)
    val signing = key.attestation.signingPublicKey?.let(Hex::decode) ?: throw NearAIException(ErrorCode.E2EE_MODEL_PUBLIC_KEY_REQUIRED)
    val encryption = Hex.decode(key.attestation.report.encryptionPublicKey) ?: throw NearAIException(ErrorCode.E2EE_MODEL_PUBLIC_KEY_REQUIRED)
    val exchange = PostQuantumExchange.seal(body, path, config.signingAlgorithm, signing, encryption, clock, entropy)
    if (synchronized(lock) { evidence[model]?.retired?.contains(key.keyId) == true }) throw NearAIException(ErrorCode.API_STALE_MODEL_KEY)

    var headers = api.headers
    val seen = HashSet<String>()
    for ((rawName, value) in original.headers) {
        val name = AttestationClient.canonicalName(rawName)
        if (name in CALLER_HEADERS_LEFT_OUT) continue
        if (seen.add(name)) headers = headers.without(name)
        headers = headers.adding(name, value)
    }
    headers = PostQuantumExchange.headers(headers, exchange.algorithm, exchange.pin).without("Host").with("Accept-Encoding", "identity")
    val request = TransportRequest(
        "POST", original.url, headers, exchange.body, original.timeout, sizeLimit(endpoint),
    )

    ensureOpen()
    val response = try {
        gateway.transport.stream(request)
    } catch (e: Exception) {
        dropGateway(gateway, e)
        throw InferenceEngine.classifySendError(e)
    }
    try {
        return receiveSealed(response, exchange, key, gateway, model, endpoint, generation)
    } catch (e: Throwable) {
        response.close()
        throw e
    }
}

private suspend fun InferenceEngine.receiveSealed(
    response: TransportStreamingResponse, exchange: PostQuantumExchange, key: ModelKeyCandidate, gateway: InferenceSession, model: String,
    endpoint: InferenceEndpoint, generation: Long,
): InferenceReply {
    val encoding = response.headers["Content-Encoding"]
    if (response.status < 200 || response.status >= 300) {
        val body = decodedBody(InferenceEngine.drain(response), encoding, endpoint)
        response.close()
        val code = InferenceEngine.errorCode(body)
        val stale = response.status == 409 && code == "stale_model_key"
        val unavailable = (response.status == 429 || response.status == 503) && code == "ephemeral_replica_unavailable"
        if (stale || unavailable) {
            retire(key.keyId, model)
            // Thrown, not returned: the client's own retries never move a request to another replica. The caller may.
            throw NearAIException(ErrorCode.API_HTTP_STATUS, mapOf("status" to response.status, "providerErrorCode" to code), isRetryable = true)
        }
        val headers = InferenceEngine.withoutBodyHeaders(response.headers)
        return InferenceReply(response.status, headers, response.peerSpkiSha256, InferenceReply.Body.Complete(body))
    }
    val mediaType = InferenceEngine.mediaTypeEssence(response.headers["Content-Type"])
    if (mediaType != if (exchange.stream) "text/event-stream" else "application/json") throw decryptionFailed()
    var headers = HttpHeaders().with("Content-Type", mediaType)
    response.headers["X-Receipt-Status"]?.let { headers = headers.with("X-Receipt-Status", it) }
    fun receipt(wire: ByteArray) = SealedReceipt(
        exchange.algorithm, exchange.signing,
        PostQuantumBinding.modelReceiptText(
            exchange.algorithm, exchange.signing, exchange.pin, exchange.requestId, exchange.endpoint, exchange.model, exchange.stream,
            exchange.body, Bytes.sha512(wire),
        ),
        key.attestation, gateway,
    )
    if (!exchange.stream) {
        val wire = decodedBody(InferenceEngine.drain(response), encoding, endpoint)
        response.close()
        val opened = exchange.openJson(wire)
        if (endpoint.isList) ListReply.check(opened.value, endpoint)
        val id = opened.value.nonNull("id")?.let { it.stringOrNull ?: throw decryptionFailed() } ?: ""
        if (!Utf8.isBlank(id)) {
            if (!PostQuantumExchange.isLookupId(id)) throw decryptionFailed()
            store(id, generation, InferenceEngine.ResponseRecord(sealed = receipt(wire)))
        }
        return InferenceReply(response.status, headers, response.peerSpkiSha256, InferenceReply.Body.Complete(opened.inner))
    }
    val source = identityStream(response, encoding, endpoint)
    val reservation = IdReservation()
    val rules = InferenceStreamRules(endpoint, PostQuantumStreamDecryptor(exchange)) { id -> reserve(id, generation, reservation) }
    val reader = InferenceEventReader(
        source, rules, scope,
        finished = { id, wire ->
            if (id.isNotEmpty()) store(id, generation, InferenceEngine.ResponseRecord(sealed = receipt(wire)), reservation)
        },
        invalid = {},
    )
    return adopt(reader, response.status, headers, response.peerSpkiSha256) { release(reservation) }
}

private fun InferenceEngine.reserve(id: String, generation: Long, reservation: IdReservation) {
    synchronized(lock) {
        if (closed) throw InferenceEngine.closedError()
        if (generation != responseGeneration || config.responseTtl == Duration.ZERO || reservation.ended) return
        if (id in reserved) throw NearAIException(ErrorCode.API_DUPLICATE_COMPLETION_ID)
        responses[id]?.let { if (clock.monotonicNanos() < it.expires) throw NearAIException(ErrorCode.API_DUPLICATE_COMPLETION_ID) }
        reservation.id = id
        reserved[id] = reservation
    }
}

private fun InferenceEngine.release(reservation: IdReservation) {
    reservation.ended = true
    val id = reservation.id ?: return
    if (reserved[id] === reservation) reserved.remove(id)
}

/** Looks the receipt up, up to three times, and checks it against the transcript kept when the reply was read. */
internal suspend fun InferenceEngine.verifySealed(id: String, receipt: SealedReceipt): VerifiedCompletionResult {
    for (attempt in 0 until RECEIPT_LOOKUPS) {
        if (attempt > 0) clock.delay((50 * attempt).milliseconds)
        var allowsRetry = true
        val json: RawJson
        try {
            val response = receipt.gateway.api.answer(
                "signature/" + AttestationClient.pathEscape(id), mapOf("signing_algo" to receipt.algorithm.wireName),
            )
            allowsRetry = response.headers["X-Should-Retry"] != "false"
            if (allowsRetry && response.status in RECEIPT_RETRY_STATUSES) continue
            json = receipt.gateway.api.read(response)
        } catch (e: NearAIException) {
            if (e.code == ErrorCode.API_TRANSPORT_FAILED && e.isRetryable) continue
            if (e.code == ErrorCode.API_HTTP_STATUS) throw NearAIException(e.code, e.details)
            dropGateway(receipt.gateway, e)
            throw e
        }
        if (isUnavailableReceipt(json)) {
            if (!allowsRetry) break
            continue
        }
        val signature = try {
            receipt.gateway.api.receipt(json)
        } catch (e: NearAIException) {
            throw NearAIException(ErrorCode.SIGNATURE_INVALID, cause = e)
        }
        val raw = Hex.decode(signature.signature)
        val message = receipt.text.toByteArray(Charsets.UTF_8)
        if (signature.kind != SignatureKind.PROVIDER_TEE || signature.signer != receipt.model.signer || signature.signedText != receipt.text ||
            raw == null || receipt.algorithm.mlDsa?.verify(receipt.signing, message, raw) != true
        ) {
            throw NearAIException(ErrorCode.SIGNATURE_INVALID)
        }
        return VerifiedCompletionResult.of(id, signature.kind, signature, receipt.model, listOf(receipt.model))
    }
    throw NearAIException(ErrorCode.API_COMPLETION_SIGNATURE_UNAVAILABLE, mapOf("providerErrorCode" to "receipt_unavailable"))
}

private fun isUnavailableReceipt(json: RawJson): Boolean {
    val fields = GoJson.parseObject(json.bytes()) ?: return false
    if (listOf("signature", "signing_algo", "text", "signature_kind", "signing_address").any { it in fields.fields }) return false
    if (fields["status"]?.stringOrNull == "unavailable") return true
    return fields["error_code"]?.stringOrNull != null && fields["message"]?.stringOrNull != null
}
