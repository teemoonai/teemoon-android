package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Bytes
import ai.teemoon.nearai.crypto.Ed25519
import ai.teemoon.nearai.crypto.Entropy
import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.json.GoJson
import ai.teemoon.nearai.json.JsonValue
import ai.teemoon.nearai.testing.FixedClock
import ai.teemoon.nearai.testing.FixtureTransport
import ai.teemoon.nearai.verifier.*
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assumptions.assumeTrue

object TestFiles {
    val root: File = File(System.getProperty("repo.root") ?: error("repo.root is not set"))
    fun file(path: String): File = File(root, path)
    fun json(path: String): JsonElement = Json.parseToJsonElement(file(path).readText())
}

internal suspend fun <T> closedWithAll(client: InferenceClient, vararg running: Deferred<T>): List<T> =
    checkNotNull(withTimeoutOrNull(20.seconds) { client.closeAndJoin(); running.toList().awaitAll() }) { "close() did not end everything that ran" }

suspend fun until(condition: suspend () -> Boolean) {
    val deadline = System.nanoTime() + 60_000_000_000L
    while (!condition()) {
        check(System.nanoTime() < deadline) { "the condition did not become true in 60 seconds" }
        delay(1)
    }
}

fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

object Turin {
    const val DETACHED = "verifier-fixtures/rs/src/dstack/fixtures/turin.scale"
    const val EMBEDDED = "test-fixtures/turin-with-chain.scale"
    const val MILAN = "test-fixtures/milan.scale"
    val crl: ByteArray get() = TestFiles.file("verifier-fixtures/rs/src/dstack/fixtures/turin.crl").readBytes()
    val vcek: ByteArray get() = TestFiles.file("verifier-fixtures/rs/src/dstack/fixtures/turin-vcek.pem").readBytes()
    val chain: ByteArray get() = TestFiles.file("verifier-fixtures/rs/src/snp/turin-ask.der").readBytes()
    val now: Instant = Instant.ofEpochSecond(1_797_292_800)
    val crlNextUpdate: Instant = Instant.ofEpochSecond(1_799_456_400)
    const val KDS = "https://kdsintf.amd.com"
    val limits = VerifierLimits(deadline = 120.seconds)
    class Read(val report: SnpReport, val paths: SnpCollateralPaths)
    val detachedReport: Read by lazy { read(DETACHED) }
    val embeddedReport: Read by lazy { read(EMBEDDED) }

    private fun read(fixture: String): Read {
        val verifier = SnpTdxVerifier(TestEngines.node(), limits)
        val report = verifier.prepare(hex(TestFiles.file(fixture).readBytes())).snpReport ?: error("fixture $fixture is not an SEV-SNP attestation")
        return Read(report, verifier.snpCollateralPaths(report))
    }

    val crlUrl: String get() = KDS + detachedReport.paths.crlPath
    val vcekUrl: String get() = KDS + detachedReport.paths.vcekPath!!
    val chainUrl: String get() = KDS + detachedReport.paths.chainPath!!

    fun ok(url: String, body: ByteArray, times: Int = 1) =
        FixtureTransport.Exchange("GET", url, List(times) { FixtureTransport.Reply.Response(200, body = body) })
}

class KdsWorld(start: Instant = Turin.now) {
    val clock = FixedClock(start)
    val caches = VerifiedCaches(clock)

    fun environment(transport: HttpTransport) =
        SdkEnvironment(transport, clock, caches = caches, verifierLimits = Turin.limits, verifierEngine = TestEngines.node())

    fun verifier(transport: HttpTransport) = AmdCpuVerifier.default(environment = environment(transport))

    suspend fun fetch(transport: HttpTransport, url: String = Turin.crlUrl, verified: Boolean = true, clock: SdkClock = this.clock): ByteArray {
        class NotVerified : Exception()
        val env = SdkEnvironment(transport, clock, caches = caches, verifierLimits = Turin.limits)
        val client = SnpCollateralClient(env)
        val request = CollateralRequest(url) { client.download(url, key = url, piece = "crl") }
        val loader = CollateralLoader(caches.amdKds)
        val got = AtomicReference(ByteArray(0))
        try {
            loader.run(listOf(request)) { entries ->
                got.set(entries[0].value)
                if (!verified) throw NotVerified()
            }
        } catch (e: NotVerified) {
        }
        return got.get()
    }
}

internal suspend fun IntelCpuVerifier.verify(quote: ByteArray, policy: TcbPolicy = TcbPolicy()): HardwareClaims = verify(Hex.encode(quote), policy)

internal suspend fun IntelCpuVerifier.verify(quoteHex: String, policy: TcbPolicy): HardwareClaims = invoke(quoteHex).accepted(policy)

internal val NearAIException.couldNotCheck: Boolean get() = when (code) {
    ErrorCode.QUOTE_VERIFICATION_FAILED -> details[NearAIException.VERIFIER_DETAIL_KEY] != null
    ErrorCode.VERIFIER_ENGINE_UNAVAILABLE, ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, ErrorCode.GPU_NRAS_REQUEST_FAILED -> true
    else -> false
}

suspend fun nearAIError(body: suspend () -> Any?): NearAIException {
    val result = try {
        body()
    } catch (e: NearAIException) {
        return e
    }
    fail("expected a NearAIException, got the result $result")
}

suspend fun <T> unwrapped(body: suspend () -> T): T =
    try { body() } catch (e: Exception) { throw CollateralUnavailable.error(e) }

class RememberDuringSleep(private val clock: FixedClock, private val during: suspend () -> Unit) : SdkClock {
    override fun now(): Instant = clock.now()
    override fun monotonicNanos(): Long = clock.monotonicNanos()
    override suspend fun awaitMonotonic(nanos: Long) = clock.awaitMonotonic(nanos)

    override suspend fun delay(duration: Duration) {
        during()
        clock.delay(duration)
    }
}

class ParkedSleep(private val clock: FixedClock) : SdkClock {
    private val gate = CompletableDeferred<Unit>()

    @Volatile var isParked = false
        private set

    fun release() { gate.complete(Unit) }
    override fun now(): Instant = clock.now()
    override fun monotonicNanos(): Long = clock.monotonicNanos()
    override suspend fun awaitMonotonic(nanos: Long) = clock.awaitMonotonic(nanos)

    override suspend fun delay(duration: Duration) {
        isParked = true
        withContext(NonCancellable) { gate.await() }
        clock.delay(duration)
    }
}

class OversizeTransport(private val bytes: Int) : HttpTransport {
    private val seen = java.util.Collections.synchronizedList(mutableListOf<Int>())
    val limits: List<Int> get() = seen.toList()

    override suspend fun send(request: TransportRequest): TransportResponse {
        seen += request.maxResponseBytes
        return TransportResponse(200, body = ByteArray(bytes))
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = throw UnsupportedOperationException("not used")
}

class EnteredTransport(private val inner: HttpTransport) : HttpTransport {
    private val count = AtomicInteger()
    val entered: Int get() = count.get()

    override suspend fun send(request: TransportRequest): TransportResponse {
        count.incrementAndGet()
        return inner.send(request)
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = inner.stream(request)
}

object CrossCheck {
    fun cases(name: String): List<JsonObject> {
        val file = TestFiles.file("verifier-fixtures/high-level/cases/$name.json")
        assumeTrue(file.isFile, "verifier-fixtures/high-level/cases/$name.json is not in this checkout")
        return Json.parseToJsonElement(file.readText()).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    }

    fun reply(reply: JsonObject, defaultBody: (Int) -> ByteArray = { ByteArray(0) }): FixtureTransport.Reply {
        val status = reply.getValue("status").jsonPrimitive.int
        val headers = HttpHeaders(reply["headers"]?.jsonObject?.map { (name, value) -> name to value.jsonPrimitive.content } ?: emptyList())
        val body = reply["body"]?.jsonPrimitive?.content?.let { repoFile(it) } ?: defaultBody(status)
        return FixtureTransport.Reply.Response(status, headers, body)
    }

    fun repoFile(reference: String): ByteArray {
        require(reference.startsWith("@")) { "expected @<repo path>, got $reference" }
        return TestFiles.file(reference.removePrefix("@")).readBytes()
    }

    fun compare(cases: List<JsonObject>, results: List<JsonObject>, unorderedRequests: Boolean = false) {
        fun normal(value: kotlinx.serialization.json.JsonElement, key: String? = null): kotlinx.serialization.json.JsonElement = when (value) {
            is JsonObject -> JsonObject(value.mapValues { normal(it.value, it.key) })
            is JsonArray -> JsonArray(value.map { normal(it) }.let { list -> if (unorderedRequests && key == "requests") list.sortedBy { it.toString() } else list })
            else -> value
        }
        val different = cases.zip(results).filter { (case, result) -> normal(case.getValue("expect")) != normal(JsonObject(result - "id")) }
        kotlin.test.assertTrue(
            different.isEmpty(),
            different.joinToString("\n") { (case, result) -> "${result.getValue("id").jsonPrimitive.content}:\n  expected ${case.getValue("expect")}\n  got      ${JsonObject(result - "id")}" },
        )
    }

    fun withoutDeclaredExtras(id: String, ours: List<String>, expected: List<String>, mayAlsoAsk: List<String>): List<String> {
        val missing = expected.toMutableList()
        val kept = ArrayList<String>()
        val left = ArrayList<String>()
        for (request in ours) {
            if (missing.remove(request)) {
                kept += request
            } else if (request in mayAlsoAsk) {
                left += request
            } else {
                kept += request
            }
        }
        if (left.isNotEmpty()) println("cross-check, $id: asked beside upstream's requests, as declared: $left")
        return if (kept.sorted() == expected.sorted()) expected else kept
    }

    fun mayAlsoAsk(case: JsonObject): List<String> = case["may_also_ask"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()

    fun undeclared(id: String, unscripted: List<TransportRequest>, mayAlsoAsk: List<String>): List<String> {
        val asked = unscripted.map { "${it.method} ${it.url}" }
        if (asked.isNotEmpty()) println("cross-check, $id: asked without a scripted reply: $asked")
        return asked.filter { it !in mayAlsoAsk }
    }

    fun write(name: String, results: List<JsonObject>) {
        System.getenv("CROSS_CHECK_HIGH_LEVEL_OUT")?.let { out ->
            val dir = java.io.File(out, "kotlin").apply { mkdirs() }
            java.io.File(dir, "$name.json").writeText(buildJsonObject { put("name", name); put("results", JsonArray(results)) }.toString())
        }
    }
}

internal class FixedEntropy(private val stream: ByteArray) : Entropy {
    var used = 0
        private set

    override fun bytes(count: Int): ByteArray {
        check(used + count <= stream.size) { "the fixed entropy ran out" }
        return stream.copyOfRange(used, used + count).also { used += count }
    }
}

internal class ClockAt(private val seconds: Long) : SdkClock {
    override fun now(): Instant = Instant.ofEpochSecond(seconds)
    override fun monotonicNanos(): Long = 0
    override suspend fun delay(duration: Duration) = Unit
}

internal fun assertCode(code: ErrorCode, block: () -> Unit): NearAIException {
    val e = assertFailsWith<NearAIException> { block() }
    assertEquals(code, e.code)
    return e
}

internal fun chatRequest(body: String, url: String = "https://example.test/v1/chat/completions", headers: HttpHeaders = HttpHeaders()) =
    TransportRequest("POST", url, headers, body.toByteArray(), purpose = RequestPurpose.INFERENCE)

internal fun PreparedE2eeChatRequest.decryptSseAll(wire: ByteArray, chunk: Int = Int.MAX_VALUE): ByteArray = runBlocking {
    val chunks = wire.asList().chunked(maxOf(1, minOf(chunk, maxOf(1, wire.size)))).map { it.toByteArray() }
    Bytes.concat(*decryptSse(chunks.asFlow()).toList().toTypedArray())
}

internal fun json(text: String): JsonValue.Obj = GoJson.parseObject(text.toByteArray())!!

internal object ModelSide {
    fun key(algo: SigningAlgorithm, secretHex: String, publicHex: String): E2eeKey {
        val raw = Hex.decode(secretHex)!!
        return if (algo == SigningAlgorithm.ECDSA) E2eeKey(algo, publicHex, raw) else E2eeKey(algo, publicHex, Ed25519.x25519Secret(raw))
    }

    class RequestFrame(val unixSeconds: Long, val nonce: ByteArray, val inner: ByteArray)

    fun decodeRequestFrame(frame: ByteArray): RequestFrame {
        if (frame.size < E2eeV4.REQUEST_HEADER_LENGTH || frame[0] != E2eeV4.FRAME_VERSION) throw decryptionFailed()
        var seconds = 0L
        for (i in 1..8) seconds = (seconds shl 8) or (frame[i].toLong() and 255)
        var length = 0L
        for (i in 25..28) length = (length shl 8) or (frame[i].toLong() and 255)
        if (length == 0L || E2eeV4.REQUEST_HEADER_LENGTH + length > frame.size) throw decryptionFailed()
        val end = E2eeV4.REQUEST_HEADER_LENGTH + length.toInt()
        if (frame.size != E2eeV4.paddedFrameLen(end, E2eeV4.REQUEST_MIN_PAD_BLOCK)) throw decryptionFailed()
        if (frame.copyOfRange(end, frame.size).any { it.toInt() != 0 }) throw decryptionFailed()
        return RequestFrame(seconds, frame.copyOfRange(9, 25), frame.copyOfRange(E2eeV4.REQUEST_HEADER_LENGTH, end))
    }

    fun encodeResponseFrame(inner: ByteArray): ByteArray {
        val out = ByteArray(E2eeV4.paddedFrameLen(E2eeV4.RESPONSE_HEADER_LENGTH + inner.size, E2eeV4.RESPONSE_MIN_PAD_BLOCK))
        for (i in 0 until 4) out[i] = (inner.size ushr (8 * (3 - i))).toByte()
        inner.copyInto(out, 4)
        return out
    }

    fun sealFrame(
        frame: ByteArray, algo: SigningAlgorithm, replyPublic: String, shared: ByteArray, requestNonce: ByteArray, salt: ByteArray,
        endpoint: String, outerStream: Boolean, kind: Byte, seq: Long, isFinal: Boolean, entropy: Entropy = Entropy.system,
    ): String {
        val key = E2eeV4.deriveResponseKey(shared, salt, algo, replyPublic, requestNonce)
        val aad = E2eeV4.responseAad(algo, replyPublic, requestNonce, salt, endpoint, outerStream, kind, seq, isFinal)
        val aead = E2eeCipher.symmetricAead(algo, key)
        val nonce = entropy.bytes(aead.nonceSize)
        return Hex.encode(Bytes.concat(salt, nonce, aead.seal(nonce, frame, aad)))
    }

    fun seal(
        payload: String, algo: SigningAlgorithm, replyPublic: String, shared: ByteArray, requestNonce: ByteArray, salt: ByteArray,
        endpoint: String, outerStream: Boolean, kind: Byte, seq: Long, isFinal: Boolean,
    ): String = sealFrame(
        encodeResponseFrame(GoJson.encode(json(payload))), algo, replyPublic, shared, requestNonce, salt, endpoint, outerStream, kind, seq, isFinal,
    )
}

internal fun VerifiedAttestation.Companion.forTest(
    signer: SigningIdentity, signingPublicKey: String? = null, isGateway: Boolean = false, instanceId: String = "",
): VerifiedAttestation =
    verified(
        bootMeasurements = null, report = AttestationReport(signer = signer), signer = signer, tcbStatus = TcbStatus.UP_TO_DATE, advisoryIds = emptyList(),
        deployment = MeasuredDeployment.of(null, ComposeManagerEvidence.NOT_PROVIDED, "", RuntimeMeasurements()), deploymentProvenance = DeploymentProvenance.NOT_CHECKED, gpuEvidence = null,
        signingPublicKey = signingPublicKey, spkiFingerprint = null, modelName = "", instanceId = instanceId, isGateway = isGateway,
    )

internal fun verifyModelResponse(request: ByteArray, response: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation) =
    attestation.verifyModelResponse(request, response, signature)

internal fun verifyGatewayResponse(request: ByteArray, response: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation) =
    attestation.verifyGatewayResponse(request, response, signature)

internal fun verifyOhttpKeyConfig(attestation: OhttpAttestation, signer: SigningIdentity): ByteArray =
    VerifiedAttestation.forTest(signer, isGateway = true).verifyOhttpKeyConfig(attestation).bytes

internal class OneReplyTransport private constructor(private val outcome: suspend (TransportRequest) -> TransportResponse) : HttpTransport {
    private val seen = mutableListOf<TransportRequest>()
    val requests: List<TransportRequest> get() = synchronized(seen) { seen.toList() }

    override suspend fun send(request: TransportRequest): TransportResponse {
        synchronized(seen) { seen += request }
        return outcome(request)
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = throw NearAIException(ErrorCode.API_INVALID_INPUT)

    companion object {
        fun reply(status: Int = 200, headers: HttpHeaders = HttpHeaders(), peer: ByteArray? = null, body: (TransportRequest) -> ByteArray) =
            OneReplyTransport { request -> TransportResponse(status, headers, body(request), peer) }
        fun failure(error: suspend () -> Throwable) = OneReplyTransport { throw error() }
    }
}

private fun eventLogRecord(log: EventLog?): JsonElement {
    val entries = log?.entries ?: return JsonNull
    return JsonArray(
        entries.map { e ->
            buildJsonObject {
                put("imr", e.imr); put("event_type", e.eventType); put("event", e.event); put("event_payload", e.eventPayload); put("digest", e.digest)
            }
        },
    )
}

internal fun attestationRecord(a: AttestationReport): JsonObject = buildJsonObject {
    put("vm_config", a.vmConfig); put("nonce", a.nonce)
    put("signer", buildJsonObject { put("signing_algo", a.signer?.signingAlgorithm?.wireName ?: ""); put("signing_address", a.signer?.signingAddress ?: "") })
    put("dstack_attestation", a.dstackAttestation); put("intel_quote", a.intelQuote); put("event_log", eventLogRecord(a.eventLog))
    put("app_compose", a.appCompose); put("reported_quote_data", a.reportedQuoteData); put("signing_public_key", a.signingPublicKey)
    put("nvidia_payload", a.nvidiaPayload); put("spki_fingerprint", a.spkiFingerprint); put("model_name", a.modelName)
    put("key_mode", a.keyMode); put("instance_id", a.instanceId)
    put(
        "compose_manager",
        a.composeManagerAttestation?.let { m ->
            buildJsonObject {
                put(
                    "actions",
                    JsonArray(
                        (m.actions ?: emptyList()).map { action ->
                            JsonObject(
                                action.fields.mapValues { (_, value) ->
                                    when (value) {
                                        is ComposeManagerAction.Value.Text -> JsonPrimitive(value.value)
                                        is ComposeManagerAction.Value.TextList -> JsonArray(value.values.map { JsonPrimitive(it) })
                                    }
                                },
                            )
                        },
                    ),
                )
                put("actions_hash", m.actionsHash); put("nonce", m.nonce); put("intel_quote", m.intelQuote); put("event_log", eventLogRecord(m.eventLog))
                put("reported_quote_data", m.reportedQuoteData)
            }
        } ?: JsonNull,
    )
}

internal suspend fun <R> CollateralLoader.run(
    requests: List<CollateralRequest>,
    evictOn: (Throwable) -> Set<Int> = { emptySet() },
    verify: suspend (List<Download<String, ByteArray>>) -> R,
): R =
    try {
        verifyWith(requests, evictOn = evictOn, verify = verify)
    } catch (e: CollateralLoader.VerifyFailure) {
        throw e.underlying
    }
