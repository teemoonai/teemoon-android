package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.math.ec.rfc7748.X25519
import org.bouncycastle.math.ec.rfc8032.Ed25519
import java.security.SecureRandom

/**
 * A model's enclave, for tests: it opens the v4 requests teemoon seals through near.ai's shared SDK and seals the replies it opens, with
 * teemoon's own earlier reading of the format (ReferenceE2EE.kt), which shares no code with the SDK.
 */
class ModelEnclave {
    private val seed = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val edPub: ByteArray = ByteArray(32).also { Ed25519.generatePublicKey(seed, 0, it, 0) }
    private val x25519Priv: ByteArray = Ed25519ToX25519.privateKey(seed)
    /** What the app seals to for this model. */
    fun peer(): E2EEPeer = E2EEPeer(edPub)
    fun sign(message: ByteArray): ByteArray = ByteArray(Ed25519.SIGNATURE_SIZE).also { Ed25519.sign(seed, 0, message, 0, message.size, it, 0) }

    /** What the enclave sees of a request: the outer JSON, the inner JSON it opened, and what its reply is sealed under. */
    class Opened(val outer: JsonObject, val inner: JsonObject, val session: E2EEV4Session) {
        val plaintext: String get() = inner.toString()
        /** A streamed reply of [texts], its last chunk ending the turn. */
        fun answer(vararg texts: String): String = sse(texts.mapIndexed { i, t -> chunk(mapOf("content" to t), if (i == texts.lastIndex) "stop" else null) }, session)
    }

    /** Opens [body] as the enclave would: the outer model and stream bind the AAD, the frame carries the nonce. [clientKey]: X-Client-Pub-Key. */
    fun open(clientKey: String?, body: String): Opened {
        val outer = Json.parseToJsonElement(body).jsonObject
        val blob = outer.getValue("encrypted_request").jsonPrimitive.content.hexToBytesOrNull()!!
        val shared = ByteArray(32).also { check(X25519.calculateAgreement(x25519Priv, 0, blob, 0, it, 0)) }
        val replyKey = clientKey!!.hexToBytesOrNull()!!
        val stream = outer["stream"]?.jsonPrimitive?.content == "true"
        val aad = E2EEV4.requestAAD(E2EESuite.ED25519, replyKey, E2EEV4.CHAT_PATH, outer.getValue("model").jsonPrimitive.content, stream)
        val frame = XChaChaPoly.open(XChaChaPoly.SealedBox.fromCombined(blob.copyOfRange(32, blob.size)), E2EEEnvelope.deriveKey(shared), aad)
        check(frame[0] == 4.toByte()) { "not a v4 frame" }
        val length = frame.copyOfRange(25, 29).fold(0) { acc, x -> acc shl 8 or (x.toInt() and 0xff) }
        return Opened(outer, Json.parseToJsonElement(String(frame.copyOfRange(29, 29 + length))).jsonObject,
            E2EEV4Session(E2EESuite.ED25519, replyKey, shared, frame.copyOfRange(9, 25), E2EEV4.CHAT_PATH, stream))
    }

    companion object {
        fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to element(v) })
        fun element(v: Any?): JsonElement = when (v) {
            null -> JsonNull
            is JsonElement -> v
            is String -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to element(x) })
            is List<*> -> JsonArray(v.map { element(it) })
            else -> error("$v")
        }
        fun chunk(delta: Map<String, Any?>, finish: String? = null, id: String = "chatcmpl-v4t"): JsonObject = obj("id" to id, "object" to "chat.completion.chunk",
            "choices" to listOf(mapOf("index" to 0, "delta" to delta, "finish_reason" to finish)))

        fun salt(): ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }

        fun sealReply(obj: JsonElement, s: E2EEV4Session, salt: ByteArray, kind: E2EEV4.FrameKind, seq: Long, isFinal: Boolean): String {
            val json = obj.toString().toByteArray()
            var frame = byteArrayOf((json.size shr 24).toByte(), (json.size shr 16).toByte(), (json.size shr 8).toByte(), json.size.toByte()) + json
            frame += ByteArray(E2EEV4.paddedLength(frame.size, 64) - frame.size)
            val key = E2EEV4.responseKey(s.sharedSecret, salt, s.suite, s.replyKey, s.requestNonce)
            val aad = E2EEV4.responseAAD(s.suite, s.replyKey, s.requestNonce, salt, s.path, s.stream, kind, seq, isFinal)
            return (salt + XChaChaPoly.seal(frame, key, null, aad).combined).toHex()
        }

        private fun record(key: String, hex: String) = "data: " + JsonObject(mapOf(key to JsonPrimitive(hex))) + "\n\n"

        /** A v4 stream: one `encrypted_event` per chunk, then `encrypted_end` and `[DONE]` unless left out. */
        fun events(chunks: List<JsonObject>, s: E2EEV4Session, end: Boolean = true, done: Boolean = true): List<String> {
            val salt = salt()
            return chunks.mapIndexed { i, c -> record("encrypted_event", sealReply(c, s, salt, E2EEV4.FrameKind.STREAM_EVENT, i.toLong(), false)) } +
                (if (end) listOf(record("encrypted_end", sealReply(obj("chunk_count" to chunks.size), s, salt, E2EEV4.FrameKind.STREAM_END, chunks.size.toLong(), true))) else emptyList()) +
                (if (done) listOf("data: [DONE]\n\n") else emptyList())
        }
        fun sse(chunks: List<JsonObject>, s: E2EEV4Session, end: Boolean = true, done: Boolean = true): String = events(chunks, s, end, done).joinToString("")
    }
}
