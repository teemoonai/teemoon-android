// TEST CODE: see ReferenceE2EE.kt.
// ports: teemoon/Confidential/E2EEV4.swift (iOS v1.2.1; teemoon-ios release/1.1.2, merge 2a5bc4f7; vectors conformance/e2ee-v4.sdk.json, inference-proxy 71ab6d13)
//
// near.ai E2EE v4 (inference-proxy docs/e2ee.md "Version 4"): the whole request JSON in one Padme-padded envelope,
// replies keyed per run from the request's ECDH secret and bound to the request nonce, frame kind and chunk_seq.
// Pinned by conformance/vendor/e2ee-v4.sdk.json. On the send path since slice 2: OpenAiTransport sends it by default (iOS; no v3 fallback since 02b74841).
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.bouncycastle.math.ec.rfc7748.X25519
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object E2EEV4 {
    const val VERSION = "4"
    val REQUEST_DOMAIN: ByteArray = "nearai-e2ee-request-v4".toByteArray()
    val RESPONSE_DOMAIN: ByteArray = "nearai-e2ee-response-v4".toByteArray()
    val RESPONSE_KEY_DOMAIN: ByteArray = "nearai-e2ee-response-key-v4".toByteArray()
    const val CHAT_PATH = "/v1/chat/completions"
    const val REQUEST_BLOCK = 256
    const val RESPONSE_BLOCK = 64

    enum class FrameKind(val code: Int) { RESPONSE(1), STREAM_EVENT(2), STREAM_END(3), STREAM_ABORT(4) }

    /** Padme bucket (the proxy's `padme_len`). */
    fun padme(length: Int): Int {
        if (length <= 1) return length
        val e = 63 - java.lang.Long.numberOfLeadingZeros(length.toLong())
        val s = 64 - java.lang.Long.numberOfLeadingZeros(e.toLong())
        val z = e - s
        if (z <= 0) return length
        val mask = (1 shl z) - 1
        return (length + mask) and mask.inv()
    }

    /** Padme bucket raised to at least one block and rounded up to a whole block. */
    fun paddedLength(length: Int, block: Int): Int {
        val p = maxOf(padme(length), block)
        return (p + block - 1) / block * block
    }

    /** ECDSA keys gain their `04`; Ed25519 keys are used as sent. */
    fun canonicalReplyKey(key: ByteArray, suite: E2EESuite): ByteArray {
        var k = key.copyOf()
        when (suite) {
            E2EESuite.ED25519 -> if (k.size != 32) throw ReferenceE2EEError.InvalidKeyLength
            E2EESuite.ECDSA -> {
                if (k.size == 64) k = byteArrayOf(0x04) + k
                if (k.size != 65 || k[0] != 0x04.toByte()) throw ReferenceE2EEError.InvalidKeyLength
            }
        }
        return k
    }

    fun requestAAD(suite: E2EESuite, replyKey: ByteArray, path: String, model: String, stream: Boolean): ByteArray =
        REQUEST_DOMAIN + byteArrayOf(suite.id.toByte()) + replyKey + byteArrayOf(0) + path.toByteArray() + byteArrayOf(0) +
            model.toByteArray() + byteArrayOf(0, if (stream) 1 else 0)

    /** Each run's own response key: HKDF over the request's ECDH secret, salted by the reply blob's salt, bound to the request nonce. */
    fun responseKey(sharedSecret: ByteArray, salt: ByteArray, suite: E2EESuite, replyKey: ByteArray, requestNonce: ByteArray): ByteArray =
        Hkdf.sha256(sharedSecret, salt, RESPONSE_KEY_DOMAIN + byteArrayOf(suite.id.toByte()) + replyKey + byteArrayOf(0) + requestNonce, 32)

    fun responseAAD(suite: E2EESuite, replyKey: ByteArray, requestNonce: ByteArray, salt: ByteArray, path: String, stream: Boolean,
                    kind: FrameKind, seq: Long, isFinal: Boolean): ByteArray {
        var aad = RESPONSE_DOMAIN + byteArrayOf(suite.id.toByte()) + replyKey + byteArrayOf(0) + requestNonce + byteArrayOf(0) + salt
        aad += byteArrayOf(0) + path.toByteArray() + byteArrayOf(0, if (stream) 1 else 0, 0, kind.code.toByte(), 0)
        aad += ByteArray(8) { (seq ushr (56 - 8 * it)).toByte() }
        return aad + byteArrayOf(if (isFinal) 1 else 0)
    }

    /** `0x04 || unix_secs_u64 || nonce_16 || len_u32 || json || zeros` to the request bucket. */
    fun requestFrame(inner: ByteArray, unixSecs: Long, nonce: ByteArray): ByteArray {
        if (nonce.size != 16 || inner.isEmpty()) throw ReferenceE2EEError.EncryptionFailed
        var frame = byteArrayOf(0x04) + ByteArray(8) { (unixSecs ushr (56 - 8 * it)).toByte() } + nonce +
            ByteArray(4) { (inner.size ushr (24 - 8 * it)).toByte() } + inner
        frame += ByteArray(paddedLength(frame.size, REQUEST_BLOCK) - frame.size)
        return frame
    }

    /** `len_u32 || json || zeros`, refused unless the length is the canonical bucket and every pad byte is zero. */
    fun unpadResponseFrame(frame: ByteArray): ByteArray {
        if (frame.size < 4) throw E2EEV4Error.BadFrame
        val length = frame.copyOfRange(0, 4).fold(0L) { acc, b -> acc shl 8 or (b.toLong() and 0xff) }
        if (length > Int.MAX_VALUE - 4) throw E2EEV4Error.BadFrame
        val end = 4 + length.toInt()
        if (end > frame.size || frame.size != paddedLength(end, RESPONSE_BLOCK) ||
            (end until frame.size).any { frame[it] != 0.toByte() }) throw E2EEV4Error.BadFrame
        return frame.copyOfRange(4, end)
    }

    /** Opens one reply blob `salt_16 || nonce || ciphertext+tag`. Returns the inner JSON bytes and the blob's salt. */
    fun openBlob(blob: ByteArray, session: E2EEV4Session, kind: FrameKind, seq: Long, isFinal: Boolean): Pair<ByteArray, ByteArray> {
        val nonceLength = if (session.suite == E2EESuite.ED25519) 24 else 12
        if (blob.size < 16 + nonceLength + 16) throw E2EEV4Error.AuthenticationFailed
        val salt = blob.copyOfRange(0, 16)
        val key = responseKey(session.sharedSecret, salt, session.suite, session.replyKey, session.requestNonce)
        val aad = responseAAD(session.suite, session.replyKey, session.requestNonce, salt, session.path, session.stream, kind, seq, isFinal)
        val sealed = blob.copyOfRange(16, blob.size)
        val frame = try {
            when (session.suite) {
                E2EESuite.ED25519 -> XChaChaPoly.open(XChaChaPoly.SealedBox.fromCombined(sealed), key, aad)
                E2EESuite.ECDSA -> Cipher.getInstance("AES/GCM/NoPadding").run {
                    init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
                    updateAAD(aad)
                    doFinal(sealed, 12, sealed.size - 12)
                }
            }
        } catch (_: Exception) { throw E2EEV4Error.AuthenticationFailed }
        return unpadResponseFrame(frame) to salt
    }

    /**
     * Seals a whole chat body to the peer's model key. `inner.model` and `inner.stream` become the outer pair.
     * [nonce], [ephemeral] and [aeadNonce] are test seams; production passes null and draws fresh ones.
     */
    fun sealChat(inner: JsonObject, peer: ReferencePeer, nowSecs: Long = System.currentTimeMillis() / 1000, nonce: ByteArray? = null,
                 ephemeral: ByteArray? = null, aeadNonce: ByteArray? = null): E2EEV4SealedRequest {
        val model = (inner["model"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content ?: throw ReferenceE2EEError.EncryptionFailed
        val streamValue = inner["stream"]
        val stream = when {
            streamValue == null || streamValue is JsonNull -> false
            streamValue is JsonPrimitive && !streamValue.isString && (streamValue.content == "true" || streamValue.content == "false") -> streamValue.content == "true"
            else -> throw ReferenceE2EEError.EncryptionFailed
        }
        val requestNonce = nonce ?: ByteArray(16).also { SecureRandom().nextBytes(it) }
        val frame = requestFrame(sorted(inner).toString().toByteArray(), maxOf(0L, nowSecs), requestNonce)
        val replyKey = peer.clientPubKeyHex.hexToBytes()
        val aad = requestAAD(E2EESuite.ED25519, replyKey, CHAT_PATH, model, stream)

        val eph = ephemeral ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
        val shared = ByteArray(32)
        // A low-order model key yields an all-zero secret: fail closed, nothing touches the wire.
        if (!X25519.calculateAgreement(eph, 0, peer.modelX25519PubKey, 0, shared, 0) || shared.all { it == 0.toByte() }) throw ReferenceE2EEError.LowOrderPublicKey
        val box = XChaChaPoly.seal(frame, E2EEEnvelope.deriveKey(shared), aeadNonce?.let { XChaChaPoly.Nonce.of(it) }, aad)
        val blob = Ed25519ToX25519.x25519PublicKey(eph) + box.combined

        val outer = linkedMapOf<String, JsonElement>("model" to JsonPrimitive(model), "encrypted_request" to JsonPrimitive(blob.toHex()))
        if (streamValue != null && streamValue !is JsonNull) outer["stream"] = JsonPrimitive(stream)
        val headers = mapOf(
            "X-Signing-Algo" to "ed25519", "X-Client-Pub-Key" to peer.clientPubKeyHex,
            "X-Model-Pub-Key" to peer.modelPubKeyHex, "X-Encryption-Version" to VERSION)
        return E2EEV4SealedRequest(sorted(JsonObject(outer)).toString().toByteArray(), headers,
            E2EEV4Session(E2EESuite.ED25519, replyKey, shared, requestNonce, CHAT_PATH, stream))
    }

    private fun sorted(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.toSortedMap().mapValues { sorted(it.value) })
        is JsonArray -> JsonArray(e.map { sorted(it) })
        else -> e
    }

    private val outerMetadataKeys = setOf("id", "object", "created", "model", "service_tier", "usage")

    /** Exactly one of [allowed] and nothing outside the metadata allowlist. Returns the ciphertext key and blob. */
    fun ciphertext(outer: JsonObject, allowed: List<String>): Pair<String, ByteArray> {
        val found = mutableListOf<Pair<String, JsonElement>>()
        for ((key, value) in outer) {
            if (key in allowed) { found += key to value; continue }
            if (key !in outerMetadataKeys) throw E2EEV4Error.UnexpectedOuter(key)
        }
        val hex = (found.singleOrNull()?.second as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content
        val blob = hex?.hexToBytesOrNull() ?: throw E2EEV4Error.UnexpectedOuter("ciphertext")
        return found[0].first to blob
    }

    /** A non-streaming reply: only the sealed object counts; the outer plaintext fields are ignored (but a stated outer id must match). */
    fun openResponse(outer: JsonObject, session: E2EEV4Session): JsonObject {
        val (_, blob) = ciphertext(outer, listOf("encrypted_response"))
        val (json, _) = openBlob(blob, session, FrameKind.RESPONSE, 0, true)
        val obj = runCatching { Json.parseToJsonElement(String(json)) }.getOrNull() as? JsonObject ?: throw E2EEV4Error.BadFrame
        val outerId = outer["id"]
        if (outerId != null && outerId !is JsonNull && (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content !=
            (outerId as? JsonPrimitive)?.takeIf { it.isString }?.content) throw E2EEV4Error.UnexpectedOuter("id")
        return obj
    }
}

sealed class E2EEV4Error(message: String) : Exception(message) {
    object AuthenticationFailed : E2EEV4Error("v4 reply failed authentication")
    object BadFrame : E2EEV4Error("v4 reply frame is not canonical")
    /** The outer JSON carried a key outside v4's plaintext metadata, or not exactly one ciphertext. */
    data class UnexpectedOuter(val key: String) : E2EEV4Error("v4 outer JSON: unexpected $key")
    object SaltChanged : E2EEV4Error("v4 stream salt changed")
    data class ChunkCountMismatch(val expected: Long, val got: Int?) : E2EEV4Error("v4 chunk count: expected $expected, got $got")
    object AfterEnd : E2EEV4Error("v4 frame after the end")
    /** `[DONE]` or the end of the body without an authenticated `encrypted_end`. */
    object Truncated : E2EEV4Error("v4 stream ended without encrypted_end")
    data class Aborted(val type: String, val code: String) : E2EEV4Error("v4 stream aborted: $type $code")
}

/** What one sealed v4 request needs kept to open its reply. Holds the ECDH secret: never log or persist it. */
class E2EEV4Session(val suite: E2EESuite, val replyKey: ByteArray, val sharedSecret: ByteArray, val requestNonce: ByteArray,
                    val path: String, val stream: Boolean)

class E2EEV4SealedRequest(val body: ByteArray, val headers: Map<String, String>, val session: E2EEV4Session)

/**
 * Opens one v4 SSE stream in order. Each frame's seq is the count so far (never read from the wire); the salt of frame 0 is
 * pinned. The stream is complete only after `encrypted_end` with the matching count. Never passes through a plaintext chunk
 * or an `event: error`. Order of checks on an `encrypted_end`: authentication (salt, seq, kind in the AAD), then the salt pin,
 * then the count.
 */
class E2EEV4StreamOpener(val session: E2EEV4Session) {
    sealed class Frame {
        class Event(val chunk: JsonObject) : Frame()
        class End(val chunkCount: Long) : Frame()
    }

    var nextSeq: Long = 0; private set
    var pinnedSalt: ByteArray? = null; private set
    var ended: Boolean = false; private set

    /** One `data:` payload (without the prefix). `[DONE]` is accepted only after the end frame. */
    fun open(data: String): Frame? {
        if (data == "[DONE]") {
            if (!ended) throw E2EEV4Error.Truncated
            return null
        }
        if (ended) throw E2EEV4Error.AfterEnd
        val outer = runCatching { Json.parseToJsonElement(data) }.getOrNull() as? JsonObject ?: throw E2EEV4Error.UnexpectedOuter("sse")
        val (field, blob) = E2EEV4.ciphertext(outer, listOf("encrypted_event", "encrypted_end", "encrypted_abort"))
        val kind = when (field) {
            "encrypted_event" -> E2EEV4.FrameKind.STREAM_EVENT
            "encrypted_end" -> E2EEV4.FrameKind.STREAM_END
            else -> E2EEV4.FrameKind.STREAM_ABORT
        }
        val (json, salt) = E2EEV4.openBlob(blob, session, kind, nextSeq, kind != E2EEV4.FrameKind.STREAM_EVENT)
        pinnedSalt?.let { if (!it.contentEquals(salt)) throw E2EEV4Error.SaltChanged }
        if (pinnedSalt == null) pinnedSalt = salt
        val obj = runCatching { Json.parseToJsonElement(String(json)) }.getOrNull() as? JsonObject ?: throw E2EEV4Error.BadFrame
        when (kind) {
            E2EEV4.FrameKind.STREAM_EVENT -> {
                nextSeq += 1
                return Frame.Event(obj)
            }
            E2EEV4.FrameKind.STREAM_END -> {
                val count = count(obj["chunk_count"])
                if (obj.size != 1 || count != nextSeq.toInt()) throw E2EEV4Error.ChunkCountMismatch(nextSeq, count)
                ended = true
                return Frame.End(nextSeq)
            }
            else -> {
                val count = count(obj["chunk_count"])
                val error = obj["error"] as? JsonObject
                if (count != nextSeq.toInt() || error == null) throw E2EEV4Error.ChunkCountMismatch(nextSeq, count)
                ended = true
                throw E2EEV4Error.Aborted((error["type"] as? JsonPrimitive)?.content ?: "?", (error["code"] as? JsonPrimitive)?.content ?: "?")
            }
        }
    }

    /** Call at the end of the body: a stream that never sent `encrypted_end` is truncated. */
    fun finish() {
        if (!ended) throw E2EEV4Error.Truncated
    }

    private fun count(value: JsonElement?): Int? {
        val p = value as? JsonPrimitive ?: return null
        if (p.isString) return null
        val d = p.content.toDoubleOrNull() ?: return null
        return if (d == Math.rint(d) && d >= 0 && d <= Int.MAX_VALUE) d.toInt() else null
    }
}
