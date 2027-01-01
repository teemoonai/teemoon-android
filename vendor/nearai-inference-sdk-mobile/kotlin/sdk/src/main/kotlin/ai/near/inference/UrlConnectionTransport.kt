package ai.near.inference

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.CookieHandler
import java.net.ResponseCache
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Uses the platform's HttpsURLConnection. */
public class UrlConnectionTransport @JvmOverloads constructor(
    private val trustRoots: KeyStore? = null,
) : HttpTransport {

    @get:JvmSynthetic
    internal val trustsThePlatformsRoots: Boolean get() = trustRoots == null

    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var connectLimit: Duration = CONNECT_LIMIT

    private val unpinned: PinningSocketFactory by lazy { PinningSocketFactory.create(trustRoots, null) }

    private val pinned = object : LinkedHashMap<String, PinningSocketFactory>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PinningSocketFactory>) = size > MAX_PINNED_FACTORIES
    }

    private fun factoryFor(pin: ByteArray?): PinningSocketFactory {
        if (pin == null) return unpinned
        val key = Spki.hex(pin)
        return synchronized(pinned) { pinned.getOrPut(key) { PinningSocketFactory.create(trustRoots, pin) } }
    }

    override suspend fun send(request: TransportRequest): TransportResponse = withConnection(request) { connection, peer ->
        val body = readBounded(connection.responseStream(), request.maxResponseBytes)
        TransportResponse(connection.responseCode, connection.headerFields(), body, peer)
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = withConnection(request) { connection, peer ->
        TransportStreamingResponse(
            connection.responseCode, connection.headerFields(),
            bodyFlow(connection, request.maxResponseBytes, AtomicBoolean(false)), peer,
            onClose = { connection.disconnect() },
        )
    }

    private fun bodyFlow(connection: HttpURLConnection, limit: Int, collected: AtomicBoolean): Flow<ByteArray> = flow {
        check(collected.compareAndSet(false, true)) { "a streaming body can be collected once" }
        val done = AtomicBoolean(false)
        coroutineScope {
            // A blocking read does not notice cancellation. Disconnecting ends it.
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { if (!done.get()) connection.disconnect() }
            }
            try {
                val input = connection.responseStream()
                var total = 0L
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = cancellable { input?.read(buffer) ?: -1 }
                    if (n < 0) break
                    total += n
                    if (total > limit) throw bodyTooLarge(limit)
                    emit(buffer.copyOf(n))
                }
            } finally {
                done.set(true)
                watcher.cancel()
                connection.disconnect()
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun <T> cancellable(block: () -> T): T = try {
        runInterruptible(block = block)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        currentCoroutineContext().ensureActive()
        throw e
    }

    private suspend fun <T> withConnection(
        request: TransportRequest,
        read: (HttpURLConnection, ByteArray?) -> T,
    ): T = withContext(Dispatchers.IO) {
        val uri = try { URI(request.url) } catch (e: Exception) {
            throw NearAIException(ErrorCode.API_INVALID_INPUT, mapOf("field" to "url"), cause = e)
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "url")
        val pin = request.pinnedSpkiSha256
        if (pin != null && scheme != "https") throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "pinnedSpkiSha256")
        // Refuse invalid header names and control characters before connecting.
        if (request.headers.any { (name, value) -> !validHeader(name, value) }) throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "headers")
        refuseProcessWideHandlers()
        val factory = if (scheme == "https") factoryFor(pin) else null
        val connection = uri.toURL().openConnection() as HttpURLConnection
        // A cache installed meanwhile would already have been captured by this connection.
        refuseProcessWideHandlers()
        val finished = AtomicBoolean(false)
        val limit = minOf(connectLimit, request.timeout)
        val watch = ConnectWatch(this, limit)
        // Disconnecting ends the blocking calls below when this coroutine is cancelled.
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally {
                if (!finished.get()) {
                    watch.abort()
                    connection.disconnect()
                }
            }
        }
        var success = false
        try {
            val result = cancellable {
                ConnectWatch.during(watch) { connectFailures(watch) { pinFailures {
                    configure(connection, request, factory, limit)
                    connection.connect()
                    watch.connected()
                    // The handshake enforced the pin. Check the connection about to be written to as well.
                    val first = checkPeer(connection, pin)
                    request.body?.let { body ->
                        connection.outputStream.use { it.write(body) }
                    }
                    // Read the key after the head: the platform may have replaced the connection while sending.
                    val status = connection.responseCode
                    val peer = if (request.body != null && (status == 401 || status == 407)) refusedPeer(connection, pin, first) else checkPeer(connection, pin)
                    read(connection, peer)
                } } }
            }
            success = true
            result
        } finally {
            finished.set(true)
            watcher.cancel()
            watch.abort()
            if (!success) connection.disconnect()
        }
    }

    private fun refuseProcessWideHandlers() {
        if (CookieHandler.getDefault() != null) {
            throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "cookie_handler_installed"))
        }
        if (ResponseCache.getDefault() != null) {
            throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "response_cache_installed"))
        }
    }

    private inline fun <T> pinFailures(block: () -> T): T = try {
        block()
    } catch (e: NearAIException) {
        throw e
    } catch (e: Exception) {
        val chain = generateSequence<Throwable>(e) { it.cause.takeIf { c -> c !== it } }.take(16).toList()
        if (chain.any { it is SpkiPinMismatchException }) {
            throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, cause = e)
        }
        if (chain.any { it is TrustFailureException }) {
            throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "tls"), cause = e)
        }
        throw e
    }

    private inline fun <T> connectFailures(watch: ConnectWatch, block: () -> T): T = try {
        block()
    } catch (e: NearAIException) {
        throw e
    } catch (e: Exception) {
        val timedOut = generateSequence<Throwable>(e) { it.cause.takeIf { c -> c !== it } }.take(16).any { it is SocketTimeoutException }
        if (watch.expired || (watch.connecting && timedOut)) {
            throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to CONNECT_TIMEOUT), isRetryable = true, cause = e)
        }
        if (watch.replacementExpired && !timedOut) throw SocketTimeoutException("connecting again ran past its limit").apply { initCause(e) }
        throw e
    }

    private fun checkPeer(connection: HttpURLConnection, pin: ByteArray?): ByteArray? {
        val peer = (connection as? HttpsURLConnection)?.let(::peerSpki)
        if (pin != null && (peer == null || !MessageDigest.isEqual(peer, pin))) {
            connection.disconnect()
            throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH)
        }
        return peer
    }

    /** A desktop JVM closes the connection when a login is refused after a streamed body, which it never sends twice, so the key seen before it is the reply's. */
    private fun refusedPeer(connection: HttpURLConnection, pin: ByteArray?, first: ByteArray?): ByteArray? = try {
        checkPeer(connection, pin)
    } catch (e: IllegalStateException) {
        first
    }

    private fun configure(connection: HttpURLConnection, request: TransportRequest, factory: SSLSocketFactory?, connectLimit: Duration) {
        connection.instanceFollowRedirects = false
        connection.useCaches = true
        connection.allowUserInteraction = false
        val millis = request.timeout.inWholeMilliseconds.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        connection.connectTimeout = connectLimit.inWholeMilliseconds.coerceIn(1, millis.toLong()).toInt()
        connection.readTimeout = millis
        if (connection is HttpsURLConnection) connection.sslSocketFactory = checkNotNull(factory)
        connection.requestMethod = request.method
        for ((name, value) in request.headers) connection.addRequestProperty(name, value)
        // Replace the platform's own values, which identify the device.
        for ((name, value) in FIXED_HEADERS) {
            if (request.headers[name] == null) connection.setRequestProperty(name, value)
        }
        val body = request.body
        if (body != null) {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size.toLong())
        }
    }

    private fun peerSpki(connection: HttpsURLConnection): ByteArray? {
        val leaf = connection.serverCertificates.firstOrNull() as? X509Certificate ?: return null
        return Spki.sha256(leaf.encoded)
    }

    private fun HttpURLConnection.responseStream(): InputStream? =
        if (responseCode >= 400) errorStream else try { inputStream } catch (e: java.io.IOException) { errorStream ?: throw e }

    private fun HttpURLConnection.headerFields(): HttpHeaders {
        val fields = mutableListOf<Pair<String, String>>()
        var i = 0
        while (true) {
            val value = getHeaderField(i) ?: break
            val name = getHeaderFieldKey(i)
            if (name != null) fields += name to value
            i++
        }
        return HttpHeaders(fields)
    }

    private fun readBounded(input: InputStream?, limit: Int): ByteArray {
        if (input == null) return ByteArray(0)
        input.use {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                total += n
                if (total > limit) throw bodyTooLarge(limit)
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }
    }

    private fun bodyTooLarge(limit: Int) = NearAIException(ErrorCode.API_BODY_TOO_LARGE, mapOf("limit" to limit))

    public companion object {
        public const val USER_AGENT: String = "inference-sdk-mobile"

        private const val MAX_PINNED_FACTORIES = 8

        private val CONNECT_LIMIT = 15.seconds

        private val FIXED_HEADERS = listOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "*/*",
            "Accept-Language" to "*",
            "Accept-Encoding" to "identity",
        )
    }
}
