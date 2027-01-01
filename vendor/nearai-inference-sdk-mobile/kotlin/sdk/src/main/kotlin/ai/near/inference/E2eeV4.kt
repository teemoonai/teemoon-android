// Ported from nearai/inference-sdk go/e2ee_v4.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Aead
import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Hex
import ai.near.inference.crypto.Hkdf
import ai.near.inference.json.GoJson
import ai.near.inference.json.JsonValue
import ai.near.inference.json.Utf8

internal object E2eeV4 {
    private val REQUEST_DOMAIN = "nearai-e2ee-request-v4".toByteArray(Charsets.US_ASCII)
    private val RESPONSE_KEY_DOMAIN = "nearai-e2ee-response-key-v4".toByteArray(Charsets.US_ASCII)
    private val RESPONSE_DOMAIN = "nearai-e2ee-response-v4".toByteArray(Charsets.US_ASCII)
    const val REQUEST_MIN_PAD_BLOCK = 256
    const val RESPONSE_MIN_PAD_BLOCK = 64
    const val REQUEST_HEADER_LENGTH = 1 + 8 + 16 + 4
    const val RESPONSE_HEADER_LENGTH = 4
    const val RESPONSE_SALT_LENGTH = 16
    const val FRAME_VERSION: Byte = 4

    const val FRAME_KIND_RESPONSE: Byte = 1
    const val FRAME_KIND_STREAM_EVENT: Byte = 2
    const val FRAME_KIND_STREAM_END: Byte = 3
    const val FRAME_KIND_STREAM_ABORT: Byte = 4

    val SUPPORTED_ENDPOINTS = listOf(
        "/v1/chat/completions",
        "/v1/completions",
        "/v1/embeddings",
        "/v1/rerank",
        "/v1/score",
        "/v1/images/generations",
    )

    private val ALLOWED_OUTER_METADATA_KEYS = setOf("id", "object", "created", "model", "service_tier", "usage")

    fun validateOuterEnvelope(body: JsonValue.Obj, vararg allowedCiphertextKeys: String) {
        for ((k, v) in body.fields) {
            if (k in allowedCiphertextKeys) continue
            if (k !in ALLOWED_OUTER_METADATA_KEYS) throw decryptionFailed()
            if (v === JsonValue.Null) continue
            val ok = when (k) {
                "id" -> !v.stringOrNull.isNullOrEmpty()
                "object", "model", "service_tier" -> v is JsonValue.Str
                "created" -> parseExactInt64(v) != null
                else -> v is JsonValue.Obj
            }
            if (!ok) throw decryptionFailed()
        }
    }

    fun supportsStream(endpointPath: String) = endpointPath == "/v1/chat/completions" || endpointPath == "/v1/completions"

    /** Padmé leaks at most O(log log n) bits of the length. */
    fun padmeLen(length: Int): Int {
        if (length <= 1) return length
        val e = 31 - Integer.numberOfLeadingZeros(length)
        val s = 32 - Integer.numberOfLeadingZeros(e)
        val z = e - s
        if (z <= 0) return length
        val mask = (1L shl z) - 1
        val padded = (length.toLong() + mask) and mask.inv()
        if (padded > Int.MAX_VALUE) throw failure(ErrorCode.API_INVALID_INPUT)
        return padded.toInt()
    }

    fun paddedFrameLen(unpaddedLength: Int, minBlock: Int): Int {
        val p = maxOf(padmeLen(unpaddedLength), minBlock).toLong()
        val rem = p % minBlock
        val total = if (rem == 0L) p else p + (minBlock - rem)
        if (total > Int.MAX_VALUE) throw failure(ErrorCode.API_INVALID_INPUT)
        return total.toInt()
    }

    fun requestAad(algo: SigningAlgorithm, replyPublic: String, endpointPath: String, outerModel: String, outerStream: Boolean): ByteArray {
        val (suite, canonical) = E2eeCipher.canonicalReplyKey(algo, replyPublic)
        return Bytes.concat(
            REQUEST_DOMAIN, byteArrayOf(suite), canonical, byteArrayOf(0),
            endpointPath.toByteArray(Charsets.UTF_8), byteArrayOf(0),
            outerModel.toByteArray(Charsets.UTF_8), byteArrayOf(0, if (outerStream) 1 else 0),
        )
    }

    fun deriveResponseKey(sharedSecret: ByteArray, responseSalt: ByteArray, algo: SigningAlgorithm, replyPublic: String, requestNonce: ByteArray): ByteArray {
        if (sharedSecret.size != 32 || responseSalt.size != RESPONSE_SALT_LENGTH || requestNonce.size != 16) throw decryptionFailed()
        val (suite, canonical) = E2eeCipher.canonicalReplyKey(algo, replyPublic)
        val info = Bytes.concat(RESPONSE_KEY_DOMAIN, byteArrayOf(suite), canonical, byteArrayOf(0), requestNonce)
        return Hkdf.derive(sharedSecret, responseSalt, info)
    }

    fun responseAad(
        algo: SigningAlgorithm, replyPublic: String, requestNonce: ByteArray, responseSalt: ByteArray, endpointPath: String,
        outerStream: Boolean, frameKind: Byte, chunkSeq: Long, isFinal: Boolean,
    ): ByteArray {
        if (responseSalt.size != RESPONSE_SALT_LENGTH || requestNonce.size != 16) throw decryptionFailed()
        val (suite, canonical) = E2eeCipher.canonicalReplyKey(algo, replyPublic)
        val seq = ByteArray(8) { (chunkSeq ushr (8 * (7 - it))).toByte() }
        return Bytes.concat(
            RESPONSE_DOMAIN, byteArrayOf(suite), canonical, byteArrayOf(0), requestNonce, byteArrayOf(0), responseSalt,
            byteArrayOf(0), endpointPath.toByteArray(Charsets.UTF_8),
            byteArrayOf(0, if (outerStream) 1 else 0, 0, frameKind, 0), seq, byteArrayOf(if (isFinal) 1 else 0),
        )
    }

    fun encodeRequestFrame(clientUnixSeconds: Long, requestNonce: ByteArray, innerJson: ByteArray): ByteArray {
        require(requestNonce.size == 16) { "request nonce size" }
        if (innerJson.size > Int.MAX_VALUE - REQUEST_HEADER_LENGTH) throw failure(ErrorCode.API_INVALID_INPUT)
        val out = ByteArray(paddedFrameLen(REQUEST_HEADER_LENGTH + innerJson.size, REQUEST_MIN_PAD_BLOCK))
        out[0] = FRAME_VERSION
        for (i in 0 until 8) out[1 + i] = (clientUnixSeconds ushr (8 * (7 - i))).toByte()
        requestNonce.copyInto(out, 9)
        for (i in 0 until 4) out[25 + i] = (innerJson.size ushr (8 * (3 - i))).toByte()
        innerJson.copyInto(out, REQUEST_HEADER_LENGTH)
        return out
    }

    fun decodeResponseFrame(frame: ByteArray): ByteArray {
        if (frame.size < RESPONSE_HEADER_LENGTH) throw decryptionFailed()
        var innerLength = 0L
        for (i in 0 until 4) innerLength = (innerLength shl 8) or (frame[i].toLong() and 255)
        if (innerLength == 0L || RESPONSE_HEADER_LENGTH + innerLength > frame.size) throw decryptionFailed()
        val payloadEnd = RESPONSE_HEADER_LENGTH + innerLength.toInt()
        if (frame.size != paddedFrameLen(payloadEnd, RESPONSE_MIN_PAD_BLOCK)) throw decryptionFailed()
        var padding = 0
        for (i in payloadEnd until frame.size) padding = padding or frame[i].toInt()
        if (padding != 0) throw decryptionFailed()
        return frame.copyOfRange(RESPONSE_HEADER_LENGTH, payloadEnd)
    }

    fun resolveEndpointPath(path: String): String =
        SUPPORTED_ENDPOINTS.firstOrNull { path == it || path.endsWith(it) } ?: throw failure(ErrorCode.API_INVALID_INPUT)

    class Payload(val body: JsonValue.Obj, val bytes: ByteArray, val salt: ByteArray)

    fun decryptPayload(
        ciphertext: String, algo: SigningAlgorithm, replyPublic: String, sharedSecret: ByteArray, requestNonce: ByteArray,
        endpointPath: String, outerStream: Boolean, frameKind: Byte, chunkSeq: Long, isFinal: Boolean, expectedSalt: ByteArray?,
    ): Payload {
        if (ciphertext.isEmpty() || algo.isPostQuantum) throw decryptionFailed()
        val blob = Hex.decode(ciphertext) ?: throw decryptionFailed()
        val nonceLength = if (algo == SigningAlgorithm.ECDSA) 12 else 24
        val headerLength = RESPONSE_SALT_LENGTH + nonceLength
        if (blob.size < headerLength + Aead.TAG_SIZE) throw decryptionFailed()
        val salt = blob.copyOfRange(0, RESPONSE_SALT_LENGTH)
        if (expectedSalt != null && !Bytes.constantTimeEquals(salt, expectedSalt)) throw decryptionFailed()
        val frame = try {
            val responseKey = deriveResponseKey(sharedSecret, salt, algo, replyPublic, requestNonce)
            val aad = responseAad(algo, replyPublic, requestNonce, salt, endpointPath, outerStream, frameKind, chunkSeq, isFinal)
            E2eeCipher.symmetricAead(algo, responseKey)
                .open(blob.copyOfRange(RESPONSE_SALT_LENGTH, headerLength), blob.copyOfRange(headerLength, blob.size), aad)
        } catch (e: NearAIException) {
            throw decryptionFailed(e)
        } ?: throw decryptionFailed()
        val inner = decodeResponseFrame(frame)
        val body = GoJson.parseObject(inner) ?: throw decryptionFailed()
        return Payload(body, inner, salt)
    }

    fun decryptResponse(
        body: JsonValue.Obj, algo: SigningAlgorithm, replyPublic: String, sharedSecret: ByteArray, requestNonce: ByteArray, endpointPath: String,
    ): Payload {
        validateOuterEnvelope(body, "encrypted_response")
        val encrypted = body["encrypted_response"]?.stringOrNull
        if (encrypted.isNullOrEmpty()) throw decryptionFailed()
        val payload = decryptPayload(
            encrypted, algo, replyPublic, sharedSecret, requestNonce, endpointPath,
            outerStream = false, frameKind = FRAME_KIND_RESPONSE, chunkSeq = 0, isFinal = true, expectedSalt = null,
        )
        val outerId = body.nonNull("id")
        if (outerId != null) {
            val outer = outerId.stringOrNull
            val inner = payload.body["id"]?.stringOrNull
            if (outer == null || inner == null || inner != outer) throw decryptionFailed()
        }
        return payload
    }

    fun parseExactInt64(v: JsonValue?): Long? {
        val s = (v as? JsonValue.Number)?.text ?: return null
        if (s.isEmpty() || s.any { it == '.' || it == 'e' || it == 'E' || it == '+' }) return null
        return s.toLongOrNull()
    }

    fun parseExactUint64(v: JsonValue?): ULong? {
        val s = (v as? JsonValue.Number)?.text ?: return null
        if (s.isEmpty() || s.any { it !in '0'..'9' }) return null
        return s.toULongOrNull()
    }

    class StreamDecryptor(
        private val key: E2eeKey,
        private val shared: ByteArray,
        private val requestNonce: ByteArray,
        private val endpoint: String,
        private val outerStream: Boolean,
    ) {
        private var chunkSeq = 0L
        private var pinnedSalt: ByteArray? = null
        var streamId = ""
            private set
        private var endSeen = false
        private var doneSeen = false

        private fun open(ciphertext: JsonValue?, kind: Byte, isFinal: Boolean): JsonValue.Obj {
            val ct = ciphertext?.stringOrNull
            if (ct.isNullOrEmpty()) throw decryptionFailed()
            val payload = decryptPayload(ct, key.algo, key.public, shared, requestNonce, endpoint, true, kind, chunkSeq, isFinal, pinnedSalt)
            if (pinnedSalt == null) pinnedSalt = payload.salt
            return payload.body
        }

        fun decrypt(record: ByteArray): ByteArray? {
            if (!outerStream) throw decryptionFailed()
            if (doneSeen) {
                if (Utf8.isBlank(record)) return null
                throw decryptionFailed()
            }
            val text = String(record, Charsets.UTF_8)
            val fields = Sse.fields(text)
            if (fields.event == "error") throw decryptionFailed()
            if (!Sse.hasDataLine(text)) return null
            if (fields.data.isEmpty()) throw decryptionFailed()
            if (fields.data == "[DONE]") {
                if (!endSeen) throw decryptionFailed()
                doneSeen = true
                return "data: [DONE]\n\n".toByteArray(Charsets.US_ASCII)
            }
            val body = GoJson.parseObject(fields.data.toByteArray(Charsets.UTF_8)) ?: throw decryptionFailed()
            validateOuterEnvelope(body, "encrypted_event", "encrypted_end", "encrypted_abort")
            val hasEvent = "encrypted_event" in body.fields
            val hasEnd = "encrypted_end" in body.fields
            val hasAbort = "encrypted_abort" in body.fields
            if (listOf(hasEvent, hasEnd, hasAbort).count { it } != 1 || endSeen) throw decryptionFailed()
            val outerId = body["id"]?.stringOrNull ?: ""

            if (hasEvent) {
                val payload = open(body["encrypted_event"], FRAME_KIND_STREAM_EVENT, isFinal = false)
                var innerId = ""
                val rawId = payload.nonNull("id")
                if (rawId != null) {
                    val id = rawId.stringOrNull
                    if (id.isNullOrEmpty()) throw decryptionFailed()
                    if (streamId.isNotEmpty() && streamId != id) throw decryptionFailed()
                    streamId = id
                    innerId = id
                }
                if (outerId.isNotEmpty() && innerId != outerId) throw decryptionFailed()
                chunkSeq++
                return Bytes.concat("data: ".toByteArray(Charsets.US_ASCII), GoJson.encode(payload), "\n\n".toByteArray(Charsets.US_ASCII))
            }

            if (hasEnd) {
                val payload = open(body["encrypted_end"], FRAME_KIND_STREAM_END, isFinal = true)
                val count = parseExactUint64(payload["chunk_count"])
                if (payload.fields.size != 1 || count == null || count != chunkSeq.toULong()) throw decryptionFailed()
                if (outerId.isNotEmpty() && streamId.isNotEmpty() && outerId != streamId) throw decryptionFailed()
                endSeen = true
                return null
            }

            val payload = open(body["encrypted_abort"], FRAME_KIND_STREAM_ABORT, isFinal = true)
            val count = parseExactUint64(payload["chunk_count"])
            val error = payload["error"]?.objectOrNull
            if (payload.fields.size != 2 || count == null || count != chunkSeq.toULong() || error == null) throw decryptionFailed()
            if (outerId.isNotEmpty() && streamId.isNotEmpty() && outerId != streamId) throw decryptionFailed()
            val message = error["message"]?.stringOrNull
            val type = error["type"]?.stringOrNull
            if (message.isNullOrEmpty() || type.isNullOrEmpty() || "code" !in error.fields) throw decryptionFailed()
            val code = when (val c = error.nonNull("code")) {
                null -> ""
                is JsonValue.Str -> c.value
                else -> (parseExactInt64(c) ?: throw decryptionFailed()).toString()
            }
            throw NearAIException(
                ErrorCode.API_STREAM_ABORTED,
                mapOf("providerErrorType" to type, "providerErrorCode" to code, "providerMessage" to message),
            )
        }

        fun finish() {
            if (!outerStream || !endSeen || !doneSeen) throw decryptionFailed()
        }
    }
}
