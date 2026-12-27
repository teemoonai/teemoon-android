package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Bytes
import ai.teemoon.nearai.crypto.Entropy
import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.testing.FixedClock
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

internal class TestGate {
    private val opened = CompletableDeferred<Unit>()

    fun open() {
        opened.complete(Unit)
    }

    suspend fun wait() = opened.await()
}

internal class TestCloud(options: Options = Options()) : HttpTransport {
    enum class Failure {
        RESET,
        TIMEOUT,
        CERTIFICATE,
        OTHER,
    }

    data class Reply(
        val status: Int = 200,
        val headers: List<Pair<String, String>> = emptyList(),
        val body: ByteArray = ByteArray(0),
        val failure: Failure? = null,
        val chunk: Int = 0,
        val dropAfter: Int? = null,
        val gate: TestGate? = null,
        val bodyGate: TestGate? = null,
        val plain: ByteArray? = null,
        val id: String? = null,
        val failsWhenCancelled: Boolean = false,
    ) {
        companion object {
            fun json(text: String, status: Int = 200, headers: List<Pair<String, String>> = emptyList()) =
                Reply(status, listOf("Content-Type" to "application/json") + headers, text.toByteArray())
            fun events(text: String, chunk: Int = 7) = Reply(headers = listOf("Content-Type" to "text/event-stream"), body = text.toByteArray(), chunk = chunk)
            fun failure(failure: Failure) = Reply(failure = failure)
        }
    }

    class Seen(
        val method: String, val path: String, val query: Map<String, String>, val headers: HttpHeaders, val body: ByteArray, val pin: ByteArray?,
        val purpose: RequestPurpose,
        val maxResponseBytes: Int,
    )

    class Signer(
        val seed: ByteArray, val fixedPublic: ByteArray? = null, val debug: Boolean = false,
        val tcbStatus: String = "UpToDate",
        val gpuEvidence: Boolean = false,
        val instanceId: String? = null,
    ) {
        val publicKey: ByteArray get() = fixedPublic ?: Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
        val address: String get() = hex(publicKey)
        fun sign(text: String): String = sign(text.toByteArray())
        fun sign(message: ByteArray): String {
            val signer = Ed25519Signer()
            signer.init(true, Ed25519PrivateKeyParameters(seed, 0))
            signer.update(message, 0, message.size)
            return hex(signer.generateSignature())
        }
    }

    data class Options(
        val tee: Boolean = false,
        val signer: Signer = Signer(ByteArray(32) { 7 }),
        val extraSigners: List<Signer> = emptyList(),
        val spki: ByteArray? = ByteArray(32) { 0x5a },
        val authorization: String? = "Bearer test",
        val signatureKind: String? = null,
        val signatureStatus: Int = 0,
        val signaturePending: Boolean = false,
        val tamperReceipt: Boolean = false,
        val receiptSigner: Signer? = null,
        val debugGateway: Boolean = false,
        val missingModelKey: Boolean = false,
        val ohttp: OhttpAttestation? = null,
        val attestationGate: TestGate? = null,
        val signatureGate: TestGate? = null,
        val gatewayReportFailures: Int = 0,
        val emptyModels: Boolean = false,
        val composeManager: Boolean = false,
        val gpuPayload: Boolean = false,
        val gpuPayloadNonce: String? = null,
        val managerNonce: String? = null,
        val metadataGate: TestGate? = null,
        val modelReportGate: TestGate? = null,
        val metadataStatus: Int = 200,
        val modelReportStatus: Int = 200,
        val receiptAddress: String? = null,
        val signaturePendingCalls: Int = 0,
        val signatureStatuses: List<Int> = emptyList(),
        val receiptAlgorithm: String = "ed25519",
    )

    private val lock = Any()
    private var current = options
    private val replies = HashMap<String, List<Reply>>()
    private val responders = HashMap<String, (Seen) -> Reply>()
    private val served = HashMap<String, Int>()
    private val seen = ArrayList<Seen>()
    private val exchanged = HashMap<String, Pair<ByteArray, ByteArray>>()
    private var gatewayReportCount = 0
    private var modelReportCount = 0
    private var signatureCount = 0
    private var lastReport: ModelReport? = null
    private val found = ArrayList<String>()
    private val inFlight = HashMap<String, Int>()
    private val maxInFlight = HashMap<String, Int>()

    var options: Options
        get() = synchronized(lock) { current }
        set(value) = synchronized(lock) { current = value }

    fun script(endpoint: String, list: List<Reply>) = synchronized(lock) {
        replies[endpoint] = list
        served[endpoint] = 0
    }

    fun respond(endpoint: String, responder: (Seen) -> Reply) = synchronized(lock) { responders[endpoint] = responder }
    fun note(id: String, request: ByteArray, response: ByteArray) = synchronized(lock) { exchanged[id] = request to response }
    val requests: List<Seen> get() = synchronized(lock) { seen.toList() }
    fun requests(suffix: String): List<Seen> = requests.filter { it.path.endsWith(suffix) }
    val gatewayReports: Int get() = synchronized(lock) { gatewayReportCount }
    val modelReports: Int get() = synchronized(lock) { modelReportCount }
    val signatureCalls: Int get() = synchronized(lock) { signatureCount }
    class ModelReport(val spki: ByteArray?, val keys: List<String>)
    val lastModelReport: ModelReport? get() = synchronized(lock) { lastReport }
    val problems: List<String> get() = synchronized(lock) { found.toList() }
    fun maxInFlight(kind: String): Int = synchronized(lock) { maxInFlight[kind] ?: 0 }

    override suspend fun send(request: TransportRequest): TransportResponse {
        val response = stream(request)
        val body = ByteArrayOutputStream()
        response.body.collect { body.write(it) }
        return TransportResponse(response.status, response.headers, body.toByteArray(), response.peerSpkiSha256)
    }

    private fun enter(kind: String) = synchronized(lock) {
        val now = (inFlight[kind] ?: 0) + 1
        inFlight[kind] = now
        maxInFlight[kind] = maxOf(maxInFlight[kind] ?: 0, now)
    }

    private fun leave(kind: String) = synchronized(lock) { inFlight[kind] = (inFlight[kind] ?: 0) - 1 }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
        val options = this.options
        val uri = java.net.URI(request.url)
        val query = LinkedHashMap<String, String>()
        for (item in (uri.rawQuery ?: "").split('&').filter { it.isNotEmpty() }) {
            query[java.net.URLDecoder.decode(item.substringBefore('='), "UTF-8")] = java.net.URLDecoder.decode(item.substringAfter('=', ""), "UTF-8")
        }
        val path = uri.rawPath
        val body = request.body ?: ByteArray(0)
        val seenNow = Seen(request.method, path, query, request.headers, body, request.pinnedSpkiSha256, request.purpose, request.maxResponseBytes)
        synchronized(lock) { seen += seenNow }
        request.pinnedSpkiSha256?.let { pin ->
            if (!pin.contentEquals(options.spki ?: ByteArray(0))) throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH)
        }
        fun problem(text: String) = synchronized(lock) { found += text }
        val gatewayReport = path.endsWith("/attestation/report") && "model" !in query
        if (gatewayReport) {
            for (name in listOf("Authorization", "Api-Key", "X-Api-Key")) if (request.headers[name] != null) problem("the gateway report request sent $name")
        } else if (options.authorization != null && request.headers["Authorization"] != options.authorization) {
            return reply(Reply.json("""{"error":"bad auth"}""", status = 401), options)
        }
        if (path.contains("/model/")) {
            enter("metadata")
            try {
                options.metadataGate?.wait()
                currentCoroutineContext().ensureActive()
            } finally {
                leave("metadata")
            }
            if (options.metadataStatus != 200) return reply(Reply.json("{}", status = options.metadataStatus), options)
            return reply(Reply.json("""{"metadata":{"providerType":"${if (options.tee) "vllm" else "proxy"}","attestationSupported":${options.tee}}}"""), options)
        }
        if (path.endsWith("/attestation/report")) {
            val kind = if (gatewayReport) "gateway-report" else "model-report:" + (query["model"] ?: "")
            enter(kind)
            try {
                if (gatewayReport) {
                    val failing = synchronized(lock) {
                        gatewayReportCount++
                        if (current.gatewayReportFailures > 0) {
                            current = current.copy(gatewayReportFailures = current.gatewayReportFailures - 1)
                            true
                        } else {
                            false
                        }
                    }
                    if (failing) return reply(Reply.json("{}", status = 503), options)
                    options.attestationGate?.wait()
                    currentCoroutineContext().ensureActive()
                } else {
                    synchronized(lock) {
                        modelReportCount++
                        lastReport = ModelReport(options.spki, (options.extraSigners + options.signer).map { it.address })
                    }
                    options.modelReportGate?.wait()
                    currentCoroutineContext().ensureActive()
                    if (options.modelReportStatus != 200) return reply(Reply.json("{}", status = options.modelReportStatus), options)
                }
                val nonce = query["nonce"] ?: ""
                val root = if (gatewayReport) {
                    val withFingerprint = query["include_tls_fingerprint"] == "true"
                    buildJsonObject {
                        put("gateway_attestation", report(options.signer, nonce, if (withFingerprint) options.spki else null, null, options.debugGateway, true, role = "gateway"))
                        options.ohttp?.let { ohttp ->
                            put(
                                "ohttp_attestation",
                                buildJsonObject {
                                    put("signing_algo", "ed25519"); put("signing_key", ohttp.signingKey); put("key_config", ohttp.keyConfig)
                                    put("signature", ohttp.signature)
                                },
                            )
                        }
                    }
                } else {
                    val ephemeral = if (query["key_mode"] == "ephemeral") query["model"] else null
                    val reports = (options.extraSigners + options.signer).map {
                        report(it, nonce, null, ephemeral, it.debug, !options.missingModelKey, role = "model", manager = options.composeManager,
                            gpu = options.gpuPayload || it.gpuEvidence, gpuNonce = options.gpuPayloadNonce, managerNonce = options.managerNonce, instanceId = it.instanceId, tcbStatus = it.tcbStatus)
                    }
                    buildJsonObject { put("model_attestations", JsonArray(if (options.tee && !options.emptyModels) reports else emptyList())) }
                }
                return reply(Reply(headers = listOf("Content-Type" to "application/json"), body = root.toString().toByteArray()), options)
            } finally {
                leave(kind)
            }
        }
        if (path.contains("/signature/")) {
            val call = synchronized(lock) { signatureCount++ }
            options.signatureGate?.wait()
            currentCoroutineContext().ensureActive()
            if (options.signaturePending || call < options.signaturePendingCalls) {
                return reply(Reply.json("""{"error_code":"pending","message":"Try later"}"""), options)
            }
            val scripted = options.signatureStatuses.getOrNull(call - options.signaturePendingCalls)
            if (scripted != null && scripted != 200) return reply(Reply.json("{}", status = scripted), options)
            if (options.signatureStatus != 0) return reply(Reply.json("{}", status = options.signatureStatus), options)
            val id = java.net.URLDecoder.decode(path.substringAfterLast('/'), "UTF-8")
            val exchange = synchronized(lock) { exchanged[id] } ?: return reply(Reply.json("{}", status = 404), options)
            val kind = options.signatureKind ?: if (options.tee) "provider_tee" else "gateway"
            val response = if (options.tamperReceipt) exchange.second + 0x20 else exchange.second
            var text = hex(Bytes.sha256(exchange.first)) + ":" + hex(Bytes.sha256(response))
            if (kind == "provider_tee") text = "$MODEL:$text"
            val signer = options.receiptSigner ?: options.signer
            val root = buildJsonObject {
                put("signature_kind", kind)
                put("text", text); put("signature", signer.sign(text)); put("signing_algo", options.receiptAlgorithm)
                put("signing_address", options.receiptAddress ?: signer.address)
            }
            return reply(Reply(headers = listOf("Content-Type" to "application/json"), body = root.toString().toByteArray()), options)
        }
        for (endpoint in listOf("chat/completions", "responses", "messages", "systemone")) {
            if (path != "/v1/$endpoint") continue
            enter("inference")
            try {
                if (request.headers["Accept-Encoding"] != "identity") problem("$endpoint did not force identity encoding")
                if (request.headers["X-No-Aliasing"] != "true") problem("$endpoint without X-No-Aliasing")
                val scripted = synchronized(lock) {
                    val list = replies[endpoint]
                    if (list.isNullOrEmpty()) {
                        null
                    } else {
                        val index = served[endpoint] ?: 0
                        served[endpoint] = index + 1
                        list[minOf(index, list.size - 1)]
                    }
                } ?: synchronized(lock) { responders[endpoint] }?.invoke(seenNow) ?: return reply(Reply.json("{}", status = 404), options)
                scripted.gate?.wait()
                currentCoroutineContext().ensureActive()
                when (scripted.failure) {
                    Failure.RESET -> throw java.net.SocketException("Connection reset")
                    Failure.TIMEOUT -> throw java.net.SocketTimeoutException("timed out")
                    Failure.CERTIFICATE -> throw javax.net.ssl.SSLHandshakeException("untrusted").apply { initCause(java.security.cert.CertificateException("untrusted")) }
                    Failure.OTHER -> throw IOException("a bad server response")
                    null -> {}
                }
                if (scripted.status in 200..299) {
                    val id = receiptId(scripted)
                    if (id.isNotEmpty()) synchronized(lock) { exchanged[id] = body to (scripted.plain ?: scripted.body) }
                }
                return reply(scripted, options)
            } finally {
                leave("inference")
            }
        }
        return reply(Reply.json("{}", status = 404), options)
    }

    private fun reply(reply: Reply, options: Options): TransportStreamingResponse {
        val closed = AtomicBoolean(false)
        val body: Flow<ByteArray> = flow {
            var at = 0
            while (true) {
                if (closed.get()) throw IOException("closed")
                if (at > 0 && reply.bodyGate != null) {
                    try {
                        reply.bodyGate.wait()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        if (reply.failsWhenCancelled) throw IOException("the connection was closed") else throw e
                    }
                    if (closed.get()) throw IOException("closed")
                }
                if (reply.dropAfter != null && at >= reply.dropAfter) throw java.net.SocketException("the connection was lost")
                if (at >= reply.body.size) return@flow
                var end = if (reply.chunk > 0) minOf(at + reply.chunk, reply.body.size) else reply.body.size
                if (reply.dropAfter != null) end = minOf(end, maxOf(reply.dropAfter, at + 1))
                val piece = reply.body.copyOfRange(at, end)
                at = end
                emit(piece)
            }
        }
        return TransportStreamingResponse(reply.status, HttpHeaders(reply.headers), body, options.spki) {
            closed.set(true)
            reply.bodyGate?.open()
        }
    }

    companion object {
        const val BASE = "https://cloud.test/v1"
        const val MODEL = "canonical/model"
        const val APP_COMPOSE = """{"docker_compose_file":"services: {}"}"""
        val READY_DIGEST: ByteArray = Bytes.sha384(byteArrayOf(1, 0, 0, 8), ":system-ready:".toByteArray())
        fun readyLog() = JsonArray(
            listOf(
                buildJsonObject {
                    put("imr", 3); put("event_type", 0x0800_0001); put("event", "system-ready"); put("event_payload", "")
                    put("digest", hex(READY_DIGEST))
                },
            ),
        )
        val fixedIntel: suspend (String) -> FixedIntelQuote = { text ->
            val q = try {
                Json.parseToJsonElement(text).jsonObject
            } catch (e: Exception) {
                throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED)
            }
            fun bytes(name: String) = Hex.decode(q[name]?.jsonPrimitive?.content ?: "") ?: ByteArray(0)
            FixedIntelQuote.of(
                tcbStatus = q["tcb_status"]?.jsonPrimitive?.content ?: "", advisoryIds = emptyList(), debugEnabled = q["debug"]?.jsonPrimitive?.boolean ?: false,
                reportData = bytes("report_data"), mrConfigId = bytes("mr_config_id"), rtmr3 = bytes("rtmr3"),
            )
        }
        private fun report(
            signer: Signer, nonce: String, fingerprint: ByteArray?, ephemeralModel: String?, debug: Boolean, withKey: Boolean, role: String = "",
            manager: Boolean = false, gpu: Boolean = false, gpuNonce: String? = null, managerNonce: String? = null,
            instanceId: String? = null, tcbStatus: String = "UpToDate",
        ): JsonElement {
            val bound = when {
                ephemeralModel != null -> EphemeralModelKey.binding(signer.publicKey, ephemeralModel, SigningAlgorithm.ED25519)
                fingerprint != null -> Bytes.sha256(signer.publicKey, fingerprint)
                else -> signer.publicKey
            }
            val reportData = bound + (Hex.decode(nonce) ?: ByteArray(0))
            val quote = buildJsonObject {
                put("tcb_status", tcbStatus); put("debug", debug); put("report_data", hex(reportData))
                put("mr_config_id", hex(byteArrayOf(1) + Bytes.sha256(APP_COMPOSE.toByteArray()) + ByteArray(15)))
                put("rtmr3", hex(Bytes.sha384(ByteArray(48), READY_DIGEST)))
                put("role", role); put("signer", signer.address)
            }
            val actionsDigest = Bytes.sha256(ComposeManagerAction.canonical(emptyList())!!)
            val managerData = actionsDigest + (Hex.decode(nonce) ?: ByteArray(0))
            val managerQuote = buildJsonObject {
                put("tcb_status", "UpToDate"); put("debug", false); put("report_data", hex(managerData))
                put("mr_config_id", hex(byteArrayOf(1) + Bytes.sha256(APP_COMPOSE.toByteArray()) + ByteArray(15)))
                put("rtmr3", hex(Bytes.sha384(ByteArray(48), READY_DIGEST)))
                put("role", "manager"); put("signer", signer.address)
            }
            return buildJsonObject {
                put("request_nonce", nonce); put("signing_algo", "ed25519"); put("signing_address", signer.address)
                put("intel_quote", quote.toString())
                put("event_log", readyLog())
                put("report_data", hex(reportData))
                put("info", buildJsonObject { instanceId?.let { put("instance_id", it) }; put("tcb_info", buildJsonObject { put("app_compose", APP_COMPOSE) }) })
                if (manager) {
                    put(
                        "compose_manager_attestation",
                        buildJsonObject {
                            put("actions", JsonArray(emptyList())); put("actions_hash", hex(actionsDigest)); put("nonce", managerNonce ?: nonce)
                            put("quote", managerQuote.toString())
                            put("event_log", readyLog())
                            put("report_data", hex(managerData))
                        },
                    )
                }
                if (gpu) put("nvidia_payload", """{"nonce":"${gpuNonce ?: nonce}","evidence":"a"}""")
                if (withKey) put("signing_public_key", hex(signer.publicKey))
                if (fingerprint != null) put("tls_cert_fingerprint", hex(fingerprint))
                if (ephemeralModel != null) {
                    put("key_mode", "ephemeral"); put("model_name", ephemeralModel)
                }
            }
        }
        private fun receiptId(reply: Reply): String {
            reply.id?.let { return it }
            reply.headers.firstOrNull { it.first.equals("x-generation-id", ignoreCase = true) }?.let { return it.second }
            val text = String(reply.plain ?: reply.body, Charsets.UTF_8)
            val match = Regex("\"id\"\\s*:\\s*\"").find(text) ?: return ""
            return text.substring(match.range.last + 1).substringBefore('"')
        }
    }
}

internal class ClientWorld(
    options: TestCloud.Options = TestCloud.Options(), transport: ((TestCloud) -> HttpTransport)? = null,
    onDelay: ((Duration) -> Unit)? = null,
    sleepers: Boolean = false,
    onMonotonic: (() -> Unit)? = null,
) {
    val cloud = TestCloud(options)
    val clock = FixedClock()

    private val clientClock: SdkClock = if (onDelay == null && !sleepers && onMonotonic == null) clock else object : SdkClock by clock {
        override fun monotonicNanos(): Long {
            onMonotonic?.invoke()
            return clock.monotonicNanos()
        }
        override suspend fun delay(duration: Duration) {
            onDelay?.invoke(duration)
            clock.delay(duration)
        }
        override suspend fun awaitMonotonic(nanos: Long) = if (sleepers) awaitCancellation() else clock.awaitMonotonic(nanos)
    }

    val environment = SdkEnvironment(
        transport = transport?.invoke(cloud) ?: cloud, clock = clientClock, timeouts = SdkTimeouts(session = 120.seconds),
        caches = VerifiedCaches(clientClock),
    )

    fun config(change: InferenceConfig.() -> Unit = {}): InferenceConfig = InferenceConfig(apiKey = "test", baseUrl = TestCloud.BASE).apply(change)

    fun engine(
        entropy: Entropy = Entropy.system, random: () -> Double = { 0.0 }, choose: (Int) -> Int = { 0 }, change: InferenceConfig.() -> Unit = {},
    ): InferenceEngine = InferenceEngine.create(
        config(change), environment, AttestationVerifier.withFixed(environment, fixedIntel = TestCloud.fixedIntel), entropy, random, choose,
    )

    fun client(change: InferenceConfig.() -> Unit = {}): InferenceClient = InferenceClient.of(engine(change = change))
}

internal fun inferenceRequest(
    endpoint: String = "chat/completions", body: String = """{"model":"canonical/model","messages":[{"role":"user","content":"review"}]}""",
    headers: HttpHeaders = HttpHeaders(),
) = TransportRequest("POST", TestCloud.BASE + "/" + endpoint, headers, body.toByteArray(), purpose = RequestPurpose.INFERENCE)

internal suspend fun expectCode(code: ErrorCode, block: suspend () -> Unit): NearAIException {
    try {
        block()
    } catch (e: NearAIException) {
        if (e.code != code) fail("expected $code, got $e", e)
        return e
    }
    fail("expected $code, got no error")
}

internal suspend fun readAllEvents(client: InferenceClient, request: TransportRequest): Pair<String, Throwable?> {
    val response = client.stream(request)
    val out = ByteArrayOutputStream()
    try {
        response.body.collect { out.write(it) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        return String(out.toByteArray(), Charsets.UTF_8) to e
    }
    return String(out.toByteArray(), Charsets.UTF_8) to null
}

internal class E2eeModel(val signer: TestCloud.Signer) {
    private val key: E2eeKey get() = ModelSide.key(SigningAlgorithm.ED25519, hex(signer.seed), signer.address)
    private val endpoint = "/v1/chat/completions"

    fun openV3(seen: TestCloud.Seen): String {
        val client = seen.headers["X-Client-Pub-Key"] ?: ""
        val content = json(String(seen.body)).fields["messages"]!!.arrayOrNull!!.items[0].objectOrNull!!["content"]?.stringOrNull ?: ""
        return E2eeCipher.decryptText(content, key, E2eeV3.fieldAad(E2eeV3.requestAad(SigningAlgorithm.ED25519, client), "messages[].content"))
    }

    fun sealV3(text: String, seen: TestCloud.Seen): String =
        E2eeCipher.encryptText(text, E2eeModelKey.of(SigningAlgorithm.ED25519, seen.headers["X-Client-Pub-Key"] ?: ""), null, Entropy.system)

    class OpenedV4(val inner: String, val client: String, val shared: ByteArray, val nonce: ByteArray, val stream: Boolean)

    fun openV4(seen: TestCloud.Seen): OpenedV4 {
        val client = seen.headers["X-Client-Pub-Key"] ?: ""
        val outer = json(String(seen.body))
        val stream = outer["stream"] == ai.teemoon.nearai.json.JsonValue.Bool(true)
        val aad = E2eeV4.requestAad(SigningAlgorithm.ED25519, client, endpoint, outer["model"]?.stringOrNull ?: "", stream)
        val opened = E2eeCipher.decrypt(outer["encrypted_request"]?.stringOrNull ?: "", key, aad)
        val frame = ModelSide.decodeRequestFrame(opened.plaintext)
        return OpenedV4(String(frame.inner), client, opened.sharedSecret, frame.nonce, stream)
    }

    private fun seal(payload: String, o: OpenedV4, kind: Byte, seq: Long, final: Boolean): String =
        ModelSide.seal(payload, SigningAlgorithm.ED25519, o.client, o.shared, o.nonce, ByteArray(16) { 0x33 }, endpoint, o.stream, kind, seq, final)

    fun replyV4(payload: String, o: OpenedV4, id: String): TestCloud.Reply =
        TestCloud.Reply.json("""{"id":"$id","encrypted_response":"${seal(payload, o, E2eeV4.FRAME_KIND_RESPONSE, 0, true)}"}""").copy(id = id)

    fun streamV4(events: List<String>, o: OpenedV4, id: String, truncated: Boolean = false): TestCloud.Reply {
        val wire = StringBuilder()
        events.forEachIndexed { i, event ->
            wire.append("""data: {"id":"$id","encrypted_event":"${seal(event, o, E2eeV4.FRAME_KIND_STREAM_EVENT, i.toLong(), false)}"}""").append("\n\n")
        }
        if (!truncated) {
            val end = seal("""{"chunk_count":${events.size}}""", o, E2eeV4.FRAME_KIND_STREAM_END, events.size.toLong(), true)
            wire.append("""data: {"encrypted_end":"$end"}""").append("\n\n").append("data: [DONE]\n\n")
        }
        return TestCloud.Reply.events(wire.toString(), chunk = 61).copy(id = id)
    }
}

internal val TransportResponse.text: String get() = String(body, Charsets.UTF_8)

internal const val CHAT_JSON = """{"id":"chat-1","choices":[{"message":{"content":"answer"}}]}"""

internal const val CHAT_EVENTS = "data: {\"id\":\"chat-1\",\"choices\":[{\"delta\":{\"content\":\"answer\"}}]}\r\n\r\ndata: [DONE]\r\n\r\n"

internal class SideBySideWorld(
    options: TestCloud.Options,
    private val onRequest: suspend (what: String) -> Unit = {},
    private val onQuote: suspend (who: String) -> Unit = {},
    private val verdict: String = "ok",
) {
    val cloud = TestCloud(options)
    val clock = FixedClock(NrasFixture.now)
    private val beginnings = ArrayList<String>()
    val began: List<String> get() = synchronized(beginnings) { beginnings.toList() }
    private fun begin(what: String) = synchronized(beginnings) { beginnings += what }

    private val transport = object : HttpTransport {
        fun name(request: TransportRequest): String = when {
            request.url.startsWith("https://nras.example/proxy") -> "nvidia-verdict"
            request.url.startsWith("https://nras.example/keys") -> "nvidia-keys"
            request.url.contains("/model/") -> "metadata"
            request.url.contains("/attestation/report") && request.url.contains("model=") -> "model-reports"
            request.url.contains("/attestation/report") -> "gateway-report"
            else -> "other"
        }
        override suspend fun send(request: TransportRequest): TransportResponse {
            val what = name(request)
            if (!what.startsWith("nvidia")) return collect(stream(request))
            begin(what)
            onRequest(what)
            return TransportResponse(200, body = if (what == "nvidia-verdict") NrasFixture.verdict(verdict) else NrasFixture.keys("test"))
        }
        override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
            val what = name(request)
            if (what.startsWith("nvidia")) {
                val r = send(request)
                return TransportStreamingResponse(r.status, r.headers, kotlinx.coroutines.flow.flowOf(r.body), null)
            }
            begin(what)
            onRequest(what)
            return cloud.stream(request)
        }
        private suspend fun collect(r: TransportStreamingResponse): TransportResponse {
            val out = java.io.ByteArrayOutputStream()
            r.body.collect { out.write(it) }
            return TransportResponse(r.status, r.headers, out.toByteArray(), r.peerSpkiSha256)
        }
    }

    val environment = SdkEnvironment(transport = transport, clock = clock, timeouts = SdkTimeouts(session = 120.seconds), caches = VerifiedCaches(clock))

    val fixedIntel: suspend (String) -> FixedIntelQuote = { text ->
        val q = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
        val role = q?.get("role")?.jsonPrimitive?.content ?: ""
        val who = if (role == "gateway" || role.isEmpty()) role else role + ":" + (q?.get("signer")?.jsonPrimitive?.content ?: "")
        begin(who)
        onQuote(who)
        TestCloud.fixedIntel(text)
    }

    val verifier: AttestationVerifier =
        AttestationVerifier.withFixed(environment, nrasUrl = NrasFixture.NRAS, jwksUrl = NrasFixture.JWKS, fixedIntel = fixedIntel)

    val nonces = Entropy { count -> ByteArray(count) { 0x5a } }

    fun engine(change: InferenceConfig.() -> Unit = {}): InferenceEngine =
        InferenceEngine.create(InferenceConfig(apiKey = "test", baseUrl = TestCloud.BASE).apply(change), environment, verifier, nonces, { 0.0 }, { 0 })

    suspend fun reports(): FetchedModelAttestations =
        AttestationClient.withEntropy("test", TestCloud.BASE, HttpHeaders(), environment, nonces).fetchModelAttestations(TestCloud.MODEL)
}
