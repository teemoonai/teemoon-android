package ai.near.inference

import ai.near.inference.crypto.AesGcm
import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Hex
import ai.near.inference.crypto.SecretExporter
import ai.near.inference.crypto.XWingHpke
import ai.near.inference.testing.FixedClock
import java.security.SecureRandom
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.asFlow
import kotlinx.serialization.json.*
import org.bouncycastle.crypto.AsymmetricCipherKeyPair
import org.bouncycastle.crypto.generators.MLDSAKeyPairGenerator
import org.bouncycastle.crypto.params.MLDSAKeyGenerationParameters
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.params.ParametersWithRandom
import org.bouncycastle.crypto.signers.MLDSASigner

internal class PostQuantumSigner(val algorithm: SigningAlgorithm) {
    private val pair = MLDSAKeyPairGenerator().run {
        val parameters = if (algorithm == SigningAlgorithm.ML_DSA_65) MLDSAParameters.ml_dsa_65 else MLDSAParameters.ml_dsa_87
        init(MLDSAKeyGenerationParameters(SecureRandom(), parameters))
        generateKeyPair()
    }
    val publicKey: ByteArray = (pair.public as MLDSAPublicKeyParameters).encoded
    val address: String get() = PostQuantumBinding.address(publicKey)

    fun sign(text: String): String {
        val message = text.toByteArray()
        val signer = MLDSASigner()
        signer.init(true, ParametersWithRandom(pair.private, SecureRandom()))
        signer.update(message, 0, message.size)
        return hex(signer.generateSignature())
    }
}

internal class PostQuantumReplica(algorithm: SigningAlgorithm, val fault: Fault = Fault.NONE) {
    enum class Fault { NONE, WRONG_BINDING, MISSING_COLLATERAL, OTHER_MODEL, WRONG_ADDRESS }

    val signer = PostQuantumSigner(algorithm)
    private val encryption: AsymmetricCipherKeyPair = XWingHpke.suite().generatePrivateKey()
    val encryptionKey: ByteArray = XWingHpke.suite().serializePublicKey(encryption.public)

    fun pin(model: String): ByteArray = PostQuantumBinding.model(signer.algorithm, model, encryptionKey, signer.publicKey)!!.pin

    fun open(body: ByteArray, endpoint: String): PostQuantumSealed {
        val outer = json(String(body))
        val model = outer["model"]!!.stringOrNull!!
        val stream = outer["stream"] == ai.near.inference.json.JsonValue.Bool(true)
        val blob = Hex.decode(outer["encrypted_request"]!!.stringOrNull!!)!!
        val pin = pin(model)
        val info = PostQuantumExchange.requestAad(pin, endpoint, model, stream)
        val recipient = XWingHpke.suite().setupBaseR(blob.copyOfRange(0, XWingHpke.ENCAPSULATED_KEY_SIZE), encryption, info)
        val frame = ModelSide.decodeRequestFrame(recipient.open(info, blob.copyOfRange(XWingHpke.ENCAPSULATED_KEY_SIZE, blob.size)))
        return PostQuantumSealed(XWingHpke.exporter(recipient), pin, frame.nonce, endpoint, model, stream, frame.inner, body)
    }
}

internal class PostQuantumSealed(
    private val exporter: SecretExporter, val pin: ByteArray, val requestId: ByteArray, val endpoint: String, val model: String, val stream: Boolean,
    val inner: ByteArray, val body: ByteArray,
) {
    fun seal(payload: String, kind: Byte, seq: Long, salt: ByteArray = ByteArray(16) { 0x33 }): String {
        fun export(label: String, count: Int) = exporter.export(Bytes.concat(label.toByteArray(), byteArrayOf(0, pin[0]), requestId, salt), count)
        val counter = ByteArray(8) { (seq ushr (8 * (7 - it))).toByte() }
        val nonce = export("nearai-e2ee-response-nonce-v4", 12)
        for (i in 0 until 8) nonce[4 + i] = (nonce[4 + i].toInt() xor counter[i].toInt()).toByte()
        val aad = Bytes.concat(
            "nearai-e2ee-response-v4".toByteArray(), pin, byteArrayOf(0), requestId, byteArrayOf(0), salt, byteArrayOf(0), endpoint.toByteArray(),
            byteArrayOf(0, if (stream) 1 else 0, 0, kind, 0), counter, byteArrayOf(if (kind == E2eeV4.FRAME_KIND_STREAM_EVENT) 0 else 1),
        )
        val frame = ModelSide.encodeResponseFrame(payload.toByteArray())
        return hex(salt + AesGcm(export("nearai-e2ee-response-key-v4", 32)).seal(nonce, frame, aad))
    }

    fun wholeReply(payload: String, outer: String = ""): String = """{$outer"encrypted_response":"${seal(payload, E2eeV4.FRAME_KIND_RESPONSE, 0)}"}"""

    fun record(field: String, payload: String, kind: Byte, seq: Long, outer: String = ""): String =
        "data: {$outer\"$field\":\"${seal(payload, kind, seq)}\"}\n\n"

    fun event(payload: String = """{"id":"a"}""", seq: Long = 0, outer: String = ""): String =
        record("encrypted_event", payload, E2eeV4.FRAME_KIND_STREAM_EVENT, seq, outer)

    fun end(count: Long, outer: String = "", payload: String = """{"chunk_count":$count}""", seq: Long = count): String =
        record("encrypted_end", payload, E2eeV4.FRAME_KIND_STREAM_END, seq, outer)

    fun streamReply(payloads: List<String>): String =
        payloads.mapIndexed { i, payload -> event(payload, i.toLong()) }.joinToString("") + end(payloads.size.toLong()) + "data: [DONE]\n\n"

    fun receipt(signer: PostQuantumSigner, reply: ByteArray): Map<String, String> {
        val text = PostQuantumBinding.modelReceiptText(
            signer.algorithm, signer.publicKey, pin, requestId, endpoint, model, stream, body, Bytes.sha512(reply),
        )
        return mapOf(
            "signature_kind" to "provider_tee", "text" to text, "signature" to signer.sign(text), "signing_algo" to signer.algorithm.wireName,
            "signing_address" to signer.address,
        )
    }
}

/** A report for the fixed quote verifier that the other suites use. */
internal object PostQuantumQuote {
    fun quote(reportData: ByteArray, missingCollateral: Boolean = false): String = buildJsonObject {
        put("tcb_status", "UpToDate"); put("report_data", hex(reportData))
        put("mr_config_id", hex(byteArrayOf(1) + Bytes.sha256(TestCloud.APP_COMPOSE.toByteArray()) + ByteArray(15)))
        put("rtmr3", hex(Bytes.sha384(ByteArray(48), TestCloud.READY_DIGEST)))
        put("missing_collateral", missingCollateral)
    }.toString()

    val read: suspend (String) -> FixedIntelQuote = { text ->
        if (Json.parseToJsonElement(text).jsonObject["missing_collateral"] == JsonPrimitive(true)) {
            throw NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, isRetryable = true)
        }
        TestCloud.fixedIntel(text)
    }
}

/** A Gateway and the replicas of its models, for ML-DSA. */
internal class PostQuantumCloud(
    algorithm: SigningAlgorithm = SigningAlgorithm.ML_DSA_65, val replicas: List<PostQuantumReplica> = listOf(PostQuantumReplica(algorithm)),
) : HttpTransport {
    class Response(val body: String = "", val status: Int = 200, val headers: List<Pair<String, String>> = listOf("Content-Type" to "application/json"))

    val gateway = PostQuantumSigner(algorithm)

    @Volatile var spki = ByteArray(32) { 0x5a }

    /** What the next inference requests are answered with, in order, before the normal reply. */
    val failures = java.util.concurrent.ConcurrentLinkedQueue<Response>()

    @Volatile var reply = """{"id":"chat-1","choices":[{"message":{"role":"assistant","content":"sealed"}}]}"""

    @Volatile var events = listOf("""{"id":"chat-2","choices":[{"delta":{"content":"sea"}}]}""", """{"id":"chat-2","choices":[{"delta":{"content":"led"}}]}""")

    @Volatile var answer: ((PostQuantumSealed) -> Response)? = null

    val lookups = java.util.concurrent.ConcurrentLinkedQueue<Response>()
    val receipts = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()

    /** Runs once a model's report is made and before it is delivered. */
    @Volatile var duringModelReport: (suspend () -> Unit)? = null

    @Volatile var changeReceipt: ((Map<String, String>) -> Map<String, String>)? = null
    val seen = java.util.concurrent.CopyOnWriteArrayList<TransportRequest>()
    val opened = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
    val answeredBy = java.util.concurrent.CopyOnWriteArrayList<Int>()

    fun requests(part: String): List<TransportRequest> = seen.filter { part in it.url }
    val gatewayReports: Int get() = requests("/attestation/report").count { "model=" !in it.url }
    val modelReports: Int get() = requests("/attestation/report").count { "model=" in it.url }

    override suspend fun send(request: TransportRequest): TransportResponse {
        val response = stream(request)
        val body = java.io.ByteArrayOutputStream()
        response.body.collect { body.write(it) }
        return TransportResponse(response.status, response.headers, body.toByteArray(), response.peerSpkiSha256)
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
        val spki = this.spki
        if (request.pinnedSpkiSha256?.contentEquals(spki) == false) throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH)
        seen += request
        val response = answer(request)
        if ("model=" in request.url) duringModelReport?.invoke()
        val pieces = response.body.toByteArray().asIterable().chunked(97) { it.toByteArray() }
        return TransportStreamingResponse(response.status, HttpHeaders(response.headers), pieces.asFlow(), spki)
    }

    private fun report(reportData: ByteArray, missingCollateral: Boolean, vararg fields: Pair<String, String>): JsonObject = buildJsonObject {
        for ((name, value) in fields) put(name, value)
        put("intel_quote", PostQuantumQuote.quote(reportData, missingCollateral))
        put("event_log", TestCloud.readyLog())
        put("report_data", hex(reportData))
        put("info", buildJsonObject { put("tcb_info", buildJsonObject { put("app_compose", TestCloud.APP_COMPOSE) }) })
    }

    private fun gatewayReport(nonce: String, tls: ByteArray?): JsonObject {
        val data = PostQuantumBinding.gatewayReportData(gateway.algorithm, gateway.publicKey, tls, Hex.decode(nonce)!!)
        val fields = mutableListOf(
            "request_nonce" to nonce, "signing_algo" to gateway.algorithm.wireName, "signing_address" to gateway.address,
            "signing_public_key" to hex(gateway.publicKey),
        )
        if (tls != null) fields += "tls_cert_fingerprint" to hex(tls)
        return buildJsonObject { put("gateway_attestation", report(data, false, *fields.toTypedArray())) }
    }

    private fun modelReport(replica: PostQuantumReplica, model: String, nonce: String): JsonObject {
        val signer = replica.signer
        val keys = PostQuantumBinding.model(signer.algorithm, model, replica.encryptionKey, signer.publicKey)!!
        val data = Bytes.sha512(keys.data, byteArrayOf(0), Hex.decode(nonce)!!)
        if (replica.fault == PostQuantumReplica.Fault.WRONG_BINDING) data[0] = (data[0].toInt() xor 1).toByte()
        return report(
            data, replica.fault == PostQuantumReplica.Fault.MISSING_COLLATERAL,
            "request_nonce" to nonce, "signing_algo" to signer.algorithm.wireName,
            "signing_address" to if (replica.fault == PostQuantumReplica.Fault.WRONG_ADDRESS) "ab".repeat(64) else signer.address,
            "signing_public_key" to hex(signer.publicKey), "encryption_public_key" to hex(replica.encryptionKey), "key_mode" to "ephemeral",
            "model_name" to if (replica.fault == PostQuantumReplica.Fault.OTHER_MODEL) "another" else model,
        )
    }

    private fun receipt(fields: Map<String, String>) = Response(JsonObject(fields.mapValues { JsonPrimitive(it.value) }).toString())

    private fun answer(request: TransportRequest): Response {
        val uri = java.net.URI(request.url)
        val query = (uri.rawQuery ?: "").split('&').filter { it.isNotEmpty() }
            .associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
        val path = uri.rawPath
        if (path.endsWith("/attestation/report")) {
            val nonce = query["nonce"]!!
            val model = query["model"] ?: return Response(gatewayReport(nonce, if (query["include_tls_fingerprint"] == "true") spki else null).toString())
            return Response(buildJsonObject { put("model_attestations", JsonArray(replicas.map { modelReport(it, model, nonce) })) }.toString())
        }
        if ("/model/" in path) return Response("""{"metadata":{"providerType":"vllm","attestationSupported":true}}""")
        if ("/signature/" in path) {
            lookups.poll()?.let { return it }
            val fields = receipts[java.net.URLDecoder.decode(path.substringAfterLast('/'), "UTF-8")] ?: return Response("{}", 404)
            return receipt(changeReceipt?.invoke(fields) ?: fields)
        }
        val endpoint = path.removePrefix("/v1/")
        failures.poll()?.let { return it }
        val body = request.body ?: ByteArray(0)
        val pin = request.headers["X-Model-Pub-Key"] ?: return plain(endpoint, body)
        val model = json(String(body))["model"]!!.stringOrNull!!
        val index = replicas.indexOfFirst { hex(it.pin(model)) == pin }
        if (index < 0) return Response("{}", 409)
        val sealed = replicas[index].open(body, "/v1/$endpoint")
        opened += sealed.inner
        answeredBy += index
        answer?.let { return it(sealed) }
        val response = if (sealed.stream) {
            Response(sealed.streamReply(events), headers = listOf("Content-Type" to "text/event-stream"))
        } else {
            Response(sealed.wholeReply(reply), headers = listOf("Content-Type" to "application/json", "X-Receipt-Status" to "available"))
        }
        val id = if (sealed.stream) "chat-2" else json(reply)["id"]?.stringOrNull ?: ""
        // The first reply under an ID keeps it, as at the service.
        receipts.putIfAbsent(id, sealed.receipt(replicas[index].signer, response.body.toByteArray()))
        return response
    }

    /** The Gateway alone signs a reply that was not sealed. */
    private fun plain(endpoint: String, body: ByteArray): Response {
        val stream = json(String(body))["stream"] == ai.near.inference.json.JsonValue.Bool(true)
        val list = endpoint == "embeddings" || endpoint == "images/generations"
        val events = listOf("Content-Type" to "text/event-stream")
        val (id, response) = when {
            list || endpoint == "rerank" || endpoint == "score" ->
                "header-1" to Response(
                    if (list) reply else """{"results":[]}""", headers = listOf("Content-Type" to "application/json", "Inference-Id" to "header-1"),
                )
            stream && endpoint == "messages" -> "msg-2" to Response(
                "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg-2\"}}\n\n" +
                    "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n",
                headers = events,
            )
            stream -> "chat-2" to Response(this.events.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n", headers = events)
            else -> (json(reply)["id"]?.stringOrNull ?: "") to Response(reply)
        }
        val text = PostQuantumBinding.gatewayReceiptText(gateway.algorithm, gateway.address, id, body, response.body.toByteArray())
        receipts[id] = mapOf(
            "signature_kind" to "gateway", "text" to text, "signature" to gateway.sign(text), "signing_algo" to gateway.algorithm.wireName,
            "signing_address" to gateway.address,
        )
        return response
    }
}

/** A client of a `PostQuantumCloud`, whose quote verifier reads the report data out of the quote. */
internal class PostQuantumWorld(val cloud: PostQuantumCloud = PostQuantumCloud()) {
    val clock = FixedClock()
    val environment = SdkEnvironment(transport = cloud, clock = clock, timeouts = SdkTimeouts(session = 120.seconds), caches = VerifiedCaches(clock))

    fun engine(e2ee: Boolean = true, choose: (Int) -> Int = { 0 }, change: InferenceConfig.() -> Unit = {}): InferenceEngine = InferenceEngine.create(
        InferenceConfig(apiKey = "test", baseUrl = TestCloud.BASE, signingAlgorithm = cloud.gateway.algorithm, e2ee = e2ee).apply(change), environment,
        AttestationVerifier.withFixed(environment, fixedIntel = PostQuantumQuote.read), random = { 0.0 }, choose = choose,
    )

    fun client(e2ee: Boolean = true, choose: (Int) -> Int = { 0 }, change: InferenceConfig.() -> Unit = {}): InferenceClient =
        InferenceClient.of(engine(e2ee, choose, change))
}
