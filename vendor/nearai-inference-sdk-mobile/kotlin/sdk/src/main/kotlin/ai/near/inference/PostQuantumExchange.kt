// Ported from nearai/inference-sdk go/pq_e2ee_v4.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Aead
import ai.near.inference.crypto.AesGcm
import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Entropy
import ai.near.inference.crypto.Hex
import ai.near.inference.crypto.SecretExporter
import ai.near.inference.crypto.XWingHpke
import ai.near.inference.json.GoJson
import ai.near.inference.json.JsonValue
import ai.near.inference.json.Utf8

/** One request sealed to a model's X-Wing key, and what is needed to open the reply. */
internal class PostQuantumExchange(
    val algorithm: SigningAlgorithm,
    val signing: ByteArray,
    val pin: ByteArray,
    val requestId: ByteArray,
    val endpoint: String,
    val model: String,
    val stream: Boolean,
    val body: ByteArray,
    private val exporter: SecretExporter,
) {
    fun responseAad(salt: ByteArray, kind: Byte, seq: Long): ByteArray = Bytes.concat(
        "nearai-e2ee-response-v4".toByteArray(Charsets.US_ASCII), pin, byteArrayOf(0), requestId, byteArrayOf(0), salt, byteArrayOf(0),
        endpoint.toByteArray(Charsets.UTF_8), byteArrayOf(0, if (stream) 1 else 0, 0, kind, 0), ByteArray(8) { (seq ushr (8 * (7 - it))).toByte() },
        byteArrayOf(if (kind == E2eeV4.FRAME_KIND_STREAM_EVENT) 0 else 1),
    )

    class Salt(var bytes: ByteArray? = null)

    class Opened(val inner: ByteArray, val value: JsonValue.Obj)

    fun open(outer: JsonValue.Obj, kind: Byte, seq: Long, salt: Salt): Opened {
        val field = FIELDS.getValue(kind)
        E2eeV4.validateOuterEnvelope(outer, field)
        val blob = outer[field]?.stringOrNull?.let(Hex::decode) ?: throw decryptionFailed()
        if (blob.size < E2eeV4.RESPONSE_SALT_LENGTH + Aead.TAG_SIZE || seq < 0 || seq >= MAX_SEQUENCE) throw decryptionFailed()
        val received = blob.copyOfRange(0, E2eeV4.RESPONSE_SALT_LENGTH)
        if (salt.bytes?.contentEquals(received) == false) throw decryptionFailed()
        salt.bytes = received
        val suffix = Bytes.concat(byteArrayOf(0, pin[0]), requestId, received)
        val key = exporter.export("nearai-e2ee-response-key-v4".toByteArray(Charsets.US_ASCII) + suffix, 32)
        val nonce = exporter.export("nearai-e2ee-response-nonce-v4".toByteArray(Charsets.US_ASCII) + suffix, 12)
        for (i in 0 until 8) nonce[4 + i] = (nonce[4 + i].toInt() xor (seq ushr (8 * (7 - i))).toInt()).toByte()
        val frame = AesGcm(key).open(nonce, blob.copyOfRange(E2eeV4.RESPONSE_SALT_LENGTH, blob.size), responseAad(received, kind, seq))
            ?: throw decryptionFailed()
        val inner = E2eeV4.decodeResponseFrame(frame)
        if (!Utf8.isValid(inner)) throw decryptionFailed()
        return Opened(inner, GoJson.parseObject(inner) ?: throw decryptionFailed())
    }

    /** A whole reply. The model's JSON comes back byte for byte. */
    fun openJson(wire: ByteArray): Opened {
        if (stream) throw decryptionFailed()
        val outer = GoJson.parseObject(wire) ?: throw decryptionFailed()
        val opened = open(outer, E2eeV4.FRAME_KIND_RESPONSE, 0, Salt())
        val outerId = outer.nonNull("id")
        if (outerId != null && (outerId.stringOrNull == null || outerId.stringOrNull != opened.value["id"]?.stringOrNull)) throw decryptionFailed()
        return opened
    }

    class Outline(val model: String, val stream: Boolean)

    companion object {
        private const val MAX_SEQUENCE = 0xffff_ffffL

        private val FIELDS = mapOf(
            E2eeV4.FRAME_KIND_RESPONSE to "encrypted_response", E2eeV4.FRAME_KIND_STREAM_EVENT to "encrypted_event",
            E2eeV4.FRAME_KIND_STREAM_END to "encrypted_end", E2eeV4.FRAME_KIND_STREAM_ABORT to "encrypted_abort",
        )

        fun isLookupId(id: String): Boolean =
            id.length in 1..255 && id != "." && id != ".." && id.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' || it in "-_.:" }

        fun outline(inner: ByteArray, endpoint: String): Outline {
            fun invalid() = NearAIException(ErrorCode.API_INVALID_INPUT)
            if (!Utf8.isValid(inner)) throw invalid()
            val parsed = GoJson.parseObject(inner) ?: throw invalid()
            val model = parsed["model"]?.stringOrNull
            if (model == null || Utf8.isBlank(model)) throw invalid()
            val stream = parsed["stream"] ?: return Outline(model, false)
            if (stream !is JsonValue.Bool || !E2eeV4.supportsStream(endpoint)) throw invalid()
            return Outline(model, stream.value)
        }

        @JvmSynthetic
        fun seal(
            inner: ByteArray, endpoint: String, algorithm: SigningAlgorithm, signing: ByteArray, encryption: ByteArray, clock: SdkClock, entropy: Entropy,
        ): PostQuantumExchange {
            fun invalid() = NearAIException(ErrorCode.API_INVALID_INPUT)
            val outline = outline(inner, endpoint)
            val keys = PostQuantumBinding.model(algorithm, outline.model, encryption, signing) ?: throw invalid()
            val requestId = entropy.bytes(16)
            val frame = E2eeV4.encodeRequestFrame(clock.now().epochSecond, requestId, inner)
            val sealed = XWingHpke.seal(frame, encryption, requestAad(keys.pin, endpoint, outline.model, outline.stream), entropy) ?: throw invalid()
            val outer = JsonValue.Obj(
                linkedMapOf("model" to JsonValue.Str(outline.model), "encrypted_request" to JsonValue.Str(Hex.encode(sealed.bytes))),
            )
            if (E2eeV4.supportsStream(endpoint)) outer["stream"] = JsonValue.Bool(outline.stream)
            return PostQuantumExchange(
                algorithm, signing, keys.pin, requestId, endpoint, outline.model, outline.stream, GoJson.encode(outer), sealed.exporter,
            )
        }

        fun requestAad(pin: ByteArray, endpoint: String, model: String, stream: Boolean): ByteArray = Bytes.concat(
            "nearai-e2ee-request-v4".toByteArray(Charsets.US_ASCII), pin, byteArrayOf(0), endpoint.toByteArray(Charsets.UTF_8), byteArrayOf(0),
            model.toByteArray(Charsets.UTF_8), byteArrayOf(0, if (stream) 1 else 0),
        )

        /** The headers of a sealed request. There is no client key header: the reply key comes out of the HPKE context. */
        fun headers(original: HttpHeaders, algorithm: SigningAlgorithm, pin: ByteArray): HttpHeaders {
            var h = original
            for (name in PreparedE2eeChatRequest.BODY_HEADERS + PreparedE2eeChatRequest.E2EE_HEADERS) h = h.without(name)
            return h.with("Content-Type", "application/json")
                .with("X-Encryption-Version", "4")
                .with("X-Signing-Algo", algorithm.wireName)
                .with("X-Key-Mode", E2eeKeyMode.EPHEMERAL.wireName)
                .with(PreparedE2eeChatRequest.NO_ALIASING_HEADER, "true")
                .with("X-Model-Pub-Key", Hex.encode(pin))
        }
    }
}

/** Opens a streamed reply record by record: events, then one end or abort frame, then `[DONE]`. */
internal class PostQuantumStreamDecryptor(private val exchange: PostQuantumExchange) {
    private val salt = PostQuantumExchange.Salt()
    private var seq = 0L
    private var endSeen = false
    private var doneSeen = false
    var streamId = ""
        private set

    fun decrypt(record: ByteArray): ByteArray? {
        if (!exchange.stream || !InferenceStreamRules.isComplete(record)) throw decryptionFailed()
        val text = String(record, Charsets.UTF_8)
        val fields = Sse.fields(text)
        if (fields.event == "error") throw decryptionFailed()
        if (!Sse.hasDataLine(text)) return null
        if (doneSeen) throw decryptionFailed()
        if (endSeen) {
            if (fields.data != "[DONE]") throw decryptionFailed()
            doneSeen = true
            return "data: [DONE]\n\n".toByteArray(Charsets.US_ASCII)
        }
        val outer = GoJson.parseObject(fields.data.toByteArray(Charsets.UTF_8)) ?: throw decryptionFailed()
        // A blank outer id says nothing, so it is dropped before the envelope is checked.
        if (outer["id"]?.stringOrNull?.let(Utf8::isBlank) == true) outer.fields.remove("id")
        val outerId = outer["id"]?.stringOrNull

        if ("encrypted_abort" in outer.fields) {
            val payload = exchange.open(outer, E2eeV4.FRAME_KIND_STREAM_ABORT, seq, salt).value
            val error = payload["error"]?.objectOrNull
            if (E2eeV4.parseExactUint64(payload["chunk_count"]) != seq.toULong() || error == null) throw decryptionFailed()
            checkTerminalId(outerId)
            throw NearAIException(
                ErrorCode.API_STREAM_ABORTED,
                mapOf("providerErrorType" to (error["type"]?.stringOrNull ?: ""), "providerMessage" to (error["message"]?.stringOrNull ?: "")),
            )
        }
        if ("encrypted_end" in outer.fields) {
            val payload = exchange.open(outer, E2eeV4.FRAME_KIND_STREAM_END, seq, salt).value
            if (payload.fields.size != 1 || E2eeV4.parseExactUint64(payload["chunk_count"]) != seq.toULong()) throw decryptionFailed()
            checkTerminalId(outerId)
            endSeen = true
            return null
        }
        val payload = exchange.open(outer, E2eeV4.FRAME_KIND_STREAM_EVENT, seq, salt).value
        val innerId = payload.nonNull("id")?.let { it.stringOrNull ?: throw decryptionFailed() } ?: ""
        if (!Utf8.isBlank(innerId)) {
            if (streamId.isNotEmpty() && streamId != innerId || !PostQuantumExchange.isLookupId(innerId)) throw decryptionFailed()
            streamId = innerId
        }
        if (outerId != null && outerId != innerId) throw decryptionFailed()
        seq++
        return Bytes.concat("data: ".toByteArray(Charsets.US_ASCII), GoJson.encode(payload), "\n\n".toByteArray(Charsets.US_ASCII))
    }

    private fun checkTerminalId(outerId: String?) {
        if (outerId != null && outerId != streamId) throw decryptionFailed()
    }

    fun finish() {
        if (!exchange.stream || !doneSeen || seq == 0L) throw decryptionFailed()
    }
}
