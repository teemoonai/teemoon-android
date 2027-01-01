// Ported from nearai/inference-sdk go/e2ee.go, go/e2ee_v4.go and go/stream.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Entropy
import ai.near.inference.crypto.Hex
import ai.near.inference.json.GoJson
import ai.near.inference.json.JsonValue
import ai.near.inference.json.Utf8
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** One encrypted request and the only key that can decrypt its reply. */
public class PreparedE2eeChatRequest private constructor(
    public val request: TransportRequest,
    private val key: E2eeKey?,
    @get:JvmSynthetic internal val postQuantum: PostQuantumExchange?,
    private val version: E2eeVersion,
    private val v4Nonce: ByteArray,
    private val v4Shared: ByteArray,
    private val v4Endpoint: String,
    private val v4OuterStream: Boolean,
) {
    public val responseContext: ModelResponseContext? get() = if (version == E2eeVersion.V4) ModelResponseContext(v4Endpoint, v4Nonce) else null

    /** Decrypts a complete reply. */
    public fun decryptJson(wire: ByteArray): ByteArray {
        postQuantum?.let { return it.openJson(wire).inner }
        if (version == E2eeVersion.V4) return GoJson.encode(openV4(wire).body)
        val body = decodeObject(wire)
        E2eeV3.decryptChat(body, key ?: throw decryptionFailed(), stream = false)
        return GoJson.encode(body)
    }

    @JvmSynthetic
    internal fun openV4(wire: ByteArray): E2eeV4.Payload {
        if (key == null || v4OuterStream) throw decryptionFailed()
        return E2eeV4.decryptResponse(decodeObject(wire), key.algo, key.public, v4Shared, v4Nonce, v4Endpoint)
    }

    /** Decrypts a streamed reply, retaining SSE controls. */
    public fun decryptSse(source: Flow<ByteArray>): Flow<ByteArray> = flow {
        val core = newSseCore()
        source.collect { chunk -> for (record in core.feed(chunk)) emit(record) }
        currentCoroutineContext().ensureActive()
        for (record in core.end()) emit(record)
        core.throwIfFailed()
        currentCoroutineContext().ensureActive()
    }

    @JvmSynthetic
    internal fun newSseCore(maxRecordBytes: Int = SseDecryptCore.DEFAULT_MAX_RECORD_BYTES): SseDecryptCore {
        val parts = sseParts()
        return SseDecryptCore(parts.decrypt, parts.finish, strictTail = version == E2eeVersion.V4, maxRecordBytes)
    }

    @get:JvmSynthetic
    internal val isV4: Boolean get() = version == E2eeVersion.V4

    @get:JvmSynthetic
    internal val expectsEventStream: Boolean get() = v4OuterStream

    internal class SseParts(val decrypt: (ByteArray) -> ByteArray?, val finish: (() -> Unit)?, val streamId: (() -> String)?)

    @JvmSynthetic
    internal fun sseParts(): SseParts {
        if (postQuantum != null) {
            val decryptor = PostQuantumStreamDecryptor(postQuantum)
            return SseParts(decryptor::decrypt, decryptor::finish) { decryptor.streamId }
        }
        if (key == null) throw decryptionFailed()
        if (version != E2eeVersion.V4) return SseParts({ transformSse(it, key) }, null, null)
        val decryptor = E2eeV4.StreamDecryptor(key, v4Shared, v4Nonce, v4Endpoint, v4OuterStream)
        return SseParts(decryptor::decrypt, decryptor::finish) { decryptor.streamId }
    }

    private fun transformSse(record: ByteArray, key: E2eeKey): ByteArray {
        val text = String(record, Charsets.UTF_8)
        val fields = Sse.fields(text)
        if (fields.data.isEmpty() || fields.data == "[DONE]" || fields.event == "error") return record
        val body = decodeObject(fields.data.toByteArray(Charsets.UTF_8))
        if ("choices" !in body.fields) return record
        E2eeV3.decryptChat(body, key, stream = true)
        return Sse.replaceData(text, String(GoJson.encode(body), Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
    }

    override fun toString(): String = "PreparedE2eeChatRequest(v${version.number}, ${postQuantum?.algorithm?.wireName ?: key?.algo?.wireName})"

    public companion object {
        public const val NO_ALIASING_HEADER: String = "X-No-Aliasing"

        @JvmSynthetic
        internal val E2EE_HEADERS: List<String> =
            listOf("X-Signing-Algo", "X-Client-Pub-Key", "X-Model-Pub-Key", "X-Encryption-Version", "X-Encrypt-All-Fields", "X-Key-Mode")
        @JvmSynthetic
        internal val BODY_HEADERS: List<String> = listOf(
            "Content-Length", "Transfer-Encoding", "Trailer", "Content-MD5", "Digest", "Content-Digest", "Repr-Digest",
            "Content-Encoding", "ETag", "Last-Modified",
        )

        @JvmStatic
        @JvmOverloads
        public fun prepare(
            request: TransportRequest, key: E2eeModelKey, version: E2eeVersion = E2eeVersion.V4, keyMode: E2eeKeyMode? = null,
        ): PreparedE2eeChatRequest = prepare(request, key, version, keyMode?.wireName, SdkClock.system, Entropy.system)

        @SdkClockApi
        @JvmStatic
        public fun prepare(
            request: TransportRequest, key: E2eeModelKey, version: E2eeVersion = E2eeVersion.V4, keyMode: E2eeKeyMode? = null, clock: SdkClock,
        ): PreparedE2eeChatRequest = prepare(request, key, version, keyMode?.wireName, clock, Entropy.system)

        @JvmStatic
        @JvmOverloads
        public fun prepareV4(
            request: TransportRequest, key: E2eeModelKey, endpointPath: String = "", keyMode: E2eeKeyMode? = null,
        ): PreparedE2eeChatRequest = prepareV4(request, key, endpointPath, keyMode?.wireName, SdkClock.system, Entropy.system)

        @SdkClockApi
        @JvmStatic
        public fun prepareV4(
            request: TransportRequest, key: E2eeModelKey, endpointPath: String = "", keyMode: E2eeKeyMode? = null, clock: SdkClock,
        ): PreparedE2eeChatRequest = prepareV4(request, key, endpointPath, keyMode?.wireName, clock, Entropy.system)

        @JvmSynthetic
        internal fun prepare(
            request: TransportRequest, key: E2eeModelKey, version: E2eeVersion, keyMode: String?, clock: SdkClock, entropy: Entropy,
        ): PreparedE2eeChatRequest {
            if (!keyMode.isNullOrEmpty() && (keyMode != "ephemeral" || version != E2eeVersion.V4)) {
                throw failure(ErrorCode.API_INVALID_INPUT)
            }
            return when (version) {
                E2eeVersion.V3 -> prepareV3(request, key, entropy)
                E2eeVersion.V4 -> prepareV4(request, key, "/v1/chat/completions", keyMode, clock, entropy)
            }
        }

        private fun decodeObject(bytes: ByteArray): JsonValue.Obj =
            GoJson.parseObject(bytes) ?: throw failure(ErrorCode.API_INVALID_RESPONSE)

        private fun headers(original: HttpHeaders, set: List<Pair<String, String>>): HttpHeaders {
            var h = original
            for (name in BODY_HEADERS + E2EE_HEADERS) h = h.without(name)
            for ((name, value) in set) h = h.with(name, value)
            return h
        }

        private fun prepareV3(request: TransportRequest, key: E2eeModelKey, entropy: Entropy): PreparedE2eeChatRequest {
            if (key.signingAlgorithm.isPostQuantum) throw failure(ErrorCode.API_INVALID_INPUT)
            val b = request.body
            if (request.method != "POST" || b == null) throw failure(ErrorCode.API_INVALID_INPUT)
            val body = decodeObject(b)
            if (body["model"]?.stringOrNull.isNullOrEmpty()) throw failure(ErrorCode.API_INVALID_INPUT)
            val clientKey = E2eeKey.generate(key.signingAlgorithm, entropy)
            val aad = E2eeV3.requestAad(key.signingAlgorithm, clientKey.public)
            E2eeV3.encryptChat(body, key, aad, entropy)
            val prepared = request.copy(
                body = GoJson.encode(body),
                headers = headers(
                    request.headers,
                    listOf(
                        "Content-Type" to "application/json",
                        "X-Signing-Algo" to key.signingAlgorithm.wireName,
                        "X-Client-Pub-Key" to clientKey.public,
                        "X-Model-Pub-Key" to key.publicKey,
                        "X-Encrypt-All-Fields" to "true",
                        NO_ALIASING_HEADER to "true",
                        "X-Encryption-Version" to "3",
                    ),
                ),
            )
            return PreparedE2eeChatRequest(prepared, clientKey, null, E2eeVersion.V3, ByteArray(16), ByteArray(0), "", false)
        }

        @JvmSynthetic
        internal fun prepareV4(
            request: TransportRequest, modelKey: E2eeModelKey, endpointPath: String, keyMode: String?, clock: SdkClock, entropy: Entropy,
        ): PreparedE2eeChatRequest {
            var key = modelKey
            if (!keyMode.isNullOrEmpty() && keyMode != "ephemeral") throw failure(ErrorCode.API_INVALID_INPUT)
            val b = request.body
            if (request.method != "POST" || b == null) throw failure(ErrorCode.API_INVALID_INPUT)
            val endpoint = E2eeV4.resolveEndpointPath(endpointPath.ifEmpty { urlPath(request.url) })
            if (key.signingAlgorithm.isPostQuantum) return prepareXWing(request, b, key, endpoint, clock, entropy)
            if (keyMode == "ephemeral") {
                if (endpoint != "/v1/chat/completions") throw failure(ErrorCode.API_INVALID_INPUT)
                var public = E2eeCipher.canonicalReplyKey(key.signingAlgorithm, key.publicKey).second
                if (key.signingAlgorithm == SigningAlgorithm.ECDSA) public = public.copyOfRange(1, public.size)
                key = E2eeModelKey.of(key.signingAlgorithm, Hex.encode(public))
            }
            val body = decodeObject(b)
            val outerModel = body["model"]?.stringOrNull
            if (outerModel == null || Utf8.isBlank(outerModel)) throw failure(ErrorCode.API_INVALID_INPUT)
            val supportsStream = E2eeV4.supportsStream(endpoint)
            var outerStream = false
            if (supportsStream) {
                val rawStream = body.nonNull("stream")
                if (rawStream != null) outerStream = (rawStream as? JsonValue.Bool)?.value ?: throw failure(ErrorCode.API_INVALID_INPUT)
            }
            val clientKey = E2eeKey.generate(key.signingAlgorithm, entropy)
            val nonce = entropy.bytes(16)
            val aad = E2eeV4.requestAad(key.signingAlgorithm, clientKey.public, endpoint, outerModel, outerStream)
            val frame = E2eeV4.encodeRequestFrame(clock.now().epochSecond, nonce, b)
            val sealed = E2eeCipher.encrypt(frame, key, aad, entropy)
            val outer = JsonValue.Obj(linkedMapOf("model" to JsonValue.Str(outerModel), "encrypted_request" to JsonValue.Str(sealed.hex)))
            if (supportsStream) outer["stream"] = JsonValue.Bool(outerStream)
            val set = mutableListOf(
                "Content-Type" to "application/json",
                "X-Signing-Algo" to key.signingAlgorithm.wireName,
                "X-Client-Pub-Key" to clientKey.public,
                "X-Model-Pub-Key" to key.publicKey,
                NO_ALIASING_HEADER to "true",
                "X-Encryption-Version" to "4",
            )
            if (!keyMode.isNullOrEmpty()) set += "X-Key-Mode" to keyMode
            val prepared = request.copy(body = GoJson.encode(outer), headers = headers(request.headers, set))
            return PreparedE2eeChatRequest(prepared, clientKey, null, E2eeVersion.V4, nonce, sealed.sharedSecret, endpoint, outerStream)
        }

        private fun prepareXWing(
            request: TransportRequest, body: ByteArray, key: E2eeModelKey, endpoint: String, clock: SdkClock, entropy: Entropy,
        ): PreparedE2eeChatRequest {
            val signing = Hex.decode(key.publicKey) ?: throw failure(ErrorCode.API_INVALID_INPUT)
            val encryption = key.encryptionPublicKey?.let(Hex::decode) ?: throw failure(ErrorCode.API_INVALID_INPUT)
            val exchange = PostQuantumExchange.seal(body, endpoint, key.signingAlgorithm, signing, encryption, clock, entropy)
            val prepared = request.copy(body = exchange.body, headers = PostQuantumExchange.headers(request.headers, exchange.algorithm, exchange.pin))
            return PreparedE2eeChatRequest(prepared, null, exchange, E2eeVersion.V4, exchange.requestId, ByteArray(0), endpoint, exchange.stream)
        }

        private fun urlPath(url: String): String = try {
            java.net.URI(url).path ?: ""
        } catch (e: java.net.URISyntaxException) {
            throw failure(ErrorCode.API_INVALID_INPUT)
        }
    }
}
