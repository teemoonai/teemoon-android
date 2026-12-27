// Ported from nearai/inference-sdk go/ohttp.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Aead
import ai.teemoon.nearai.crypto.AesGcm
import ai.teemoon.nearai.crypto.Bytes
import ai.teemoon.nearai.crypto.Entropy
import ai.teemoon.nearai.crypto.Hkdf
import ai.teemoon.nearai.crypto.Hpke
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Sends same-origin requests through the gateway's OHTTP relay under an authenticated key. */
public class OhttpTransport private constructor(
    keyConfig: ByteArray,
    baseUrl: String,
    private val base: HttpTransport,
    forwardedHeaders: List<String>,
    private val entropy: Entropy,
) : HttpTransport {
    @JvmOverloads
    public constructor(keyConfig: VerifiedOhttpKeyConfig, baseUrl: String, base: HttpTransport, forwardedHeaders: List<String> = emptyList()) :
        this(keyConfig.bytes, baseUrl, base, forwardedHeaders, Entropy.system)

    private val header: ByteArray
    private val publicKey: ByteArray
    private val relayScheme: String
    private val relayAuthority: String
    private val forwarded: Set<String>

    init {
        val parsed = OhttpKeyConfig.parse(keyConfig)
        header = byteArrayOf(parsed.keyId, 0, 32, 0, 1, 0, 1)
        publicKey = parsed.publicKey
        val url = UrlOrigin.parse(baseUrl)
        if (url == null || url.hasUserInfo) throw NearAIException(ErrorCode.API_INVALID_INPUT)
        relayScheme = url.scheme
        relayAuthority = url.authority
        forwarded = (forwardedHeaders.map(BinaryHttp::lower) + "authorization").toSet()
    }

    public val relayUrl: String get() = "$relayScheme://$relayAuthority/ohttp"

    override suspend fun send(request: TransportRequest): TransportResponse {
        val response = stream(request)
        try {
            val body = ByteArrayOutputStream()
            response.body.collect { body.write(it) }
            return TransportResponse(response.status, response.headers, body.toByteArray(), response.peerSpkiSha256)
        } finally {
            response.close()
        }
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
        val url = UrlOrigin.parse(request.url)
        if (url == null || url.scheme != relayScheme || url.authority != relayAuthority) throw NearAIException(ErrorCode.API_INVALID_INPUT)
        val plain = BinaryHttp.encodeRequest(request.method, url.scheme, url.authority, url.requestUri, request.headers, request.body ?: ByteArray(0))
        val sender = Hpke.setupBaseSender(publicKey, Bytes.concat(REQUEST_LABEL, byteArrayOf(0), header), entropy)
            ?: throw NearAIException(ErrorCode.OHTTP_ENCRYPTION_FAILED)
        val chunks = plain.size / BinaryHttp.CHUNK_SIZE
        val sealedSize = BinaryHttp.CHUNK_SIZE + Aead.TAG_SIZE
        val wire = ByteArray(header.size + sender.enc.size + chunks * sealedSize + (chunks - 1) * BinaryHttp.varint(sealedSize.toLong()).size + 1)
        header.copyInto(wire, 0)
        sender.enc.copyInto(wire, header.size)
        var at = header.size + sender.enc.size
        val buffer = ByteArray(BinaryHttp.CHUNK_SIZE)
        for (index in 0 until chunks) {
            val final = index == chunks - 1
            plain.copyInto(buffer, index * BinaryHttp.CHUNK_SIZE, BinaryHttp.CHUNK_SIZE)
            val chunk = sender.seal(buffer, if (final) OhttpChunkReader.FINAL else null)
            val length = BinaryHttp.varint(if (final) 0 else chunk.size.toLong())
            length.copyInto(wire, at)
            chunk.copyInto(wire, at + length.size)
            at += length.size + chunk.size
        }
        check(at == wire.size) { "OHTTP request size" }

        val hop = BinaryHttp.hopHeaders(request.headers)
        val outerFields = ArrayList<Pair<String, String>>()
        for ((name, value) in request.headers) {
            val n = BinaryHttp.lower(name)
            if (n in forwarded && !n.startsWith("content-") && n !in hop && n != "host" && n !in NEVER_FORWARDED) outerFields += name to value
        }
        // These replace any forwarded header of the same name.
        val outerHeaders = HttpHeaders(outerFields).with("Content-Type", "message/ohttp-chunked-req").with("Incremental", "?1")
            .with("Accept-Encoding", "identity")
        // The encrypted body carries chunk tags, lengths and framing as well.
        val outerLimit = minOf(Int.MAX_VALUE.toLong(), request.maxResponseBytes.toLong() + request.maxResponseBytes / 512 + (2L shl 20)).toInt()
        val outer = TransportRequest(
            "POST", relayUrl, outerHeaders, wire, request.timeout, outerLimit,
            request.pinnedSpkiSha256, RequestPurpose.OHTTP_RELAY,
        )

        val response = base.stream(outer)
        if (response.status < 200 || response.status >= 300) {
            response.close()
            // The client's retry rules need the relay's status and headers.
            throw NearAIException(
                ErrorCode.API_HTTP_STATUS, mapOf("status" to response.status),
                isRetryable = response.status == 429 || response.status >= 500,
                cause = RelayStatus(response.status, response.headers),
            )
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val closed = AtomicBoolean(false)
        val close = {
            if (closed.compareAndSet(false, true)) {
                scope.cancel()
                response.close()
            }
        }
        try {
            val contentType = BinaryHttp.lower((response.headers["Content-Type"] ?: "").substringBefore(';').trim())
            val encoding = BinaryHttp.lower((response.headers["Content-Encoding"] ?: "").trim())
            if (contentType != "message/ohttp-chunked-res" || (encoding.isNotEmpty() && encoding != "identity")) throw ohttpDecryptionFailed()
            val channel = response.body.buffer(Channel.RENDEZVOUS).produceIn(scope)
            val outerReader = OuterReader(ChannelSource(channel))
            val reader = guarded {
                val responseNonce = outerReader.readExact(16)
                val secret = sender.export(RESPONSE_LABEL, 16)
                val prk = Hkdf.extract(Bytes.concat(sender.enc, responseNonce), secret)
                val aead = AesGcm(Hkdf.expand(prk, "key".toByteArray(Charsets.US_ASCII), 16))
                val nonce = Hkdf.expand(prk, "nonce".toByteArray(Charsets.US_ASCII), 12)
                BhttpResponseReader(PlainReader(OhttpChunkReader(outerReader, aead, nonce)), request.method)
            }
            val head = guarded { reader.readHead() }
            if (head.empty) {
                close()
                return TransportStreamingResponse(head.status, head.headers, flow { }, response.peerSpkiSha256)
            }
            val limit = request.maxResponseBytes.toLong()
            val body: Flow<ByteArray> = flow {
                try {
                    var received = 0L
                    while (true) {
                        val piece = guarded { reader.nextBody() } ?: break
                        received += piece.size
                        if (received > limit) throw NearAIException(ErrorCode.API_BODY_TOO_LARGE)
                        emit(piece)
                    }
                } finally {
                    close()
                }
            }
            return TransportStreamingResponse(head.status, head.headers, body, response.peerSpkiSha256, onClose = close)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private suspend fun <T> guarded(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: NearAIException) {
        if (e.code == ErrorCode.OHTTP_DECRYPTION_FAILED) throw e else throw ohttpDecryptionFailed(e)
    } catch (e: Exception) {
        throw ohttpDecryptionFailed(e)
    }

    private class ChannelSource(private val channel: ReceiveChannel<ByteArray>) : ChunkSource {
        override suspend fun next(): ByteArray? = channel.receiveCatching().let { result ->
            result.exceptionOrNull()?.let { throw it }
            result.getOrNull()
        }
    }

    override fun toString(): String = "OhttpTransport($relayUrl)"

    internal companion object {
        @JvmSynthetic
        internal fun withEntropy(keyConfig: ByteArray, baseUrl: String, base: HttpTransport, forwardedHeaders: List<String>, entropy: Entropy) =
            OhttpTransport(keyConfig, baseUrl, base, forwardedHeaders, entropy)

        private val REQUEST_LABEL = "message/bhttp chunked request".toByteArray(Charsets.US_ASCII)
        private val RESPONSE_LABEL = "message/bhttp chunked response".toByteArray(Charsets.US_ASCII)
        private val NEVER_FORWARDED =
            setOf("x-signing-algo", "x-client-pub-key", "x-model-pub-key", "x-encryption-version", "x-key-mode", "x-encrypt-all-fields")
    }
}

internal class UrlOrigin private constructor(val scheme: String, val authority: String, val requestUri: String, val hasUserInfo: Boolean) {
    companion object {
        fun parse(url: String): UrlOrigin? {
            val uri = try {
                java.net.URI(url)
            } catch (e: java.net.URISyntaxException) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val raw = uri.rawAuthority ?: return null
            val host = raw.substringAfterLast('@')
            if (host.isEmpty() || uri.host.isNullOrEmpty()) return null
            val path = uri.rawPath.orEmpty().ifEmpty { "/" }
            val query = uri.rawQuery?.let { "?$it" } ?: ""
            return UrlOrigin(scheme, host, path + query, hasUserInfo = raw.contains('@'))
        }
    }
}

internal class RelayStatus(val status: Int, val headers: HttpHeaders) : Exception("the relay answered $status")
