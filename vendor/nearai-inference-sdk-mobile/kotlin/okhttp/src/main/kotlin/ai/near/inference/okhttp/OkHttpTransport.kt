package ai.near.inference.okhttp

import ai.near.inference.ErrorCode
import ai.near.inference.HttpHeaders
import ai.near.inference.HttpTransport
import ai.near.inference.NearAIException
import ai.near.inference.Spki
import ai.near.inference.TransportRequest
import ai.near.inference.TransportResponse
import ai.near.inference.TransportStreamingResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Uses OkHttp. The caller owns the client passed in. */
public class OkHttpTransport @JvmOverloads constructor(
    client: OkHttpClient = OkHttpClient(),
    private val trustRoots: KeyStore? = null,
) : HttpTransport {

    private val base: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        // The caller's client must not replace the host name check or add pins of its own.
        .hostnameVerifier(DEFAULTS.hostnameVerifier)
        .certificatePinner(DEFAULTS.certificatePinner)
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .addInterceptor(ConnectingInterceptor)
        .apply { networkInterceptors().add(0, ConnectedInterceptor) }
        .addNetworkInterceptor(ObservingInterceptor)
        .build()

    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var connectLimit: Duration = CONNECT_LIMIT

    private val unpinned: OkHttpClient by lazy { clientFor(null) }

    private val pinned = object : LinkedHashMap<String, OkHttpClient>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OkHttpClient>): Boolean {
            if (size <= MAX_PINNED_CLIENTS) return false
            eldest.value.connectionPool.evictAll()
            return true
        }
    }

    private fun clientFor(pin: ByteArray?): OkHttpClient {
        val trust = PinCheckingTrustManager.create(trustRoots, pin)
        return base.newBuilder()
            .connectionPool(ConnectionPool())
            .sslSocketFactory(FreshContextSocketFactory(trust), trust)
            .build()
    }

    private fun pooled(pin: ByteArray?): OkHttpClient {
        if (pin == null) return unpinned
        return synchronized(pinned) { pinned.getOrPut(Spki.hex(pin)) { clientFor(pin) } }
    }

    override suspend fun send(request: TransportRequest): TransportResponse {
        val (call, response, observed) = execute(request)
        return try {
            val body = runBlocking(call) { readBounded(response, request.maxResponseBytes) }
            TransportResponse(response.code, observed.headers(response), body, observed.peer)
        } finally {
            response.close()
        }
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
        val (call, response, observed) = execute(request)
        return TransportStreamingResponse(
            response.code, observed.headers(response), bodyFlow(call, response, request.maxResponseBytes, AtomicBoolean(false)), observed.peer,
            onClose = {
                call.cancel()
                response.close()
            },
        )
    }

    private class Observed(pin: ByteArray?, private val startLimit: (Connecting) -> Unit) {
        val pin: ByteArray? = pin?.copyOf()

        @Volatile var connecting: Connecting? = null

        fun startConnecting() {
            val next = Connecting()
            connecting = next
            startLimit(next)
        }

        @Volatile var peer: ByteArray? = null

        @Volatile var received: Headers? = null

        fun headers(response: Response): HttpHeaders {
            val all = received ?: response.headers
            return HttpHeaders((0 until all.size).map { all.name(it) to all.value(it) })
        }
    }

    private class Connecting {
        private val state = AtomicInteger(0)
        fun connected(): Boolean = state.compareAndSet(0, 1) || state.get() == 1
        fun expire(): Boolean = state.compareAndSet(0, 2)
        val expired: Boolean get() = state.get() == 2
        val unfinished: Boolean get() = state.get() != 1
    }

    private object ConnectingInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            chain.request().tag(Observed::class.java)?.startConnecting()
            return chain.proceed(chain.request())
        }
    }

    private object ConnectedInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            if (chain.request().tag(Observed::class.java)?.connecting?.connected() == false) throw SocketTimeoutException("connecting ran past its limit")
            return chain.proceed(chain.request())
        }
    }

    private object ObservingInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val observed = chain.request().tag(Observed::class.java) ?: throw IOException("a request that did not come from the transport")
            val leaf = chain.connection()?.handshake()?.peerCertificates?.firstOrNull() as? X509Certificate
            val peer = leaf?.let { try { Spki.sha256(it.encoded) } catch (e: IllegalArgumentException) { null } }
            val pin = observed.pin
            if (pin != null && (peer == null || !MessageDigest.isEqual(peer, pin))) throw SpkiPinMismatchException()
            observed.peer = peer
            val response = chain.proceed(chain.request())
            if (response.code == 503 && response.header("Retry-After") != null) {
                observed.received = response.headers
                return response.newBuilder().removeHeader("Retry-After").build()
            }
            return response
        }
    }

    private data class Executed(val call: Call, val response: Response, val observed: Observed)

    private suspend fun execute(request: TransportRequest): Executed {
        val url = request.url
        val scheme = url.substringBefore(':', "").lowercase()
        if (scheme != "https" && scheme != "http") throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "url")
        val pin = request.pinnedSpkiSha256
        if (pin != null && scheme != "https") throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "pinnedSpkiSha256")
        // Refuse invalid header names and control characters before connecting.
        val token = "!#$%&'*+-.^_`|~0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        for ((name, value) in request.headers) {
            val valid = name.isNotEmpty() && name.all { it in token } &&
                value.toByteArray(Charsets.UTF_8).all { b -> (b.toInt() and 255).let { c -> (c >= 0x20 && c != 0x7f) || c == 0x09 } }
            if (!valid) throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "headers")
        }
        val limit = minOf(connectLimit, request.timeout)
        // Use real time, whatever dispatcher the caller runs on.
        val clock = CoroutineScope(Dispatchers.Default + Job())
        var started: Call? = null
        val observed = Observed(pin) { connecting ->
            clock.launch {
                delay(limit)
                if (connecting.expire()) started?.cancel()
            }
        }
        val built = try {
            val builder = Request.Builder().url(url).tag(Observed::class.java, observed)
            for ((name, value) in request.headers) builder.addHeader(name, value)
            // Replace the platform's own values, which identify the device.
            for ((name, value) in FIXED_HEADERS) if (request.headers[name] == null) builder.header(name, value)
            builder.method(request.method, body(request)).build()
        } catch (e: IllegalArgumentException) {
            throw NearAIException(ErrorCode.API_INVALID_INPUT, mapOf("field" to "request"), cause = e)
        }
        val millis = request.timeout.inWholeMilliseconds.coerceIn(1, Int.MAX_VALUE.toLong())
        val client = pooled(pin).newBuilder()
            .connectTimeout(limit.inWholeMilliseconds.coerceIn(1, millis), TimeUnit.MILLISECONDS).readTimeout(millis, TimeUnit.MILLISECONDS).writeTimeout(millis, TimeUnit.MILLISECONDS)
            .build()
        val call = client.newCall(built)
        started = call
        val response = try {
            suspendCancellableCoroutine<Response> { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        continuation.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        // Close the response of a caller that already left.
                        continuation.resume(response) { _, _, _ -> response.close() }
                    }
                })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw mapped(e, observed.connecting)
        } finally {
            clock.cancel()
        }
        // A reply without an observed key must not pass for a pinned one.
        val peer = observed.peer
        if (pin != null && (peer == null || !MessageDigest.isEqual(peer, pin))) {
            call.cancel()
            response.close()
            throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH)
        }
        return Executed(call, response, observed)
    }

    private fun body(request: TransportRequest): RequestBody? {
        val bytes = request.body
        if (bytes != null) return bytes.toRequestBody(null)
        return if (request.method.uppercase() in setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")) ByteArray(0).toRequestBody(null) else null
    }

    private fun mapped(e: Exception, connecting: Connecting?): Exception {
        if (e is NearAIException) return e
        val chain = generateSequence<Throwable>(e) { it.cause.takeIf { c -> c !== it } }.take(16).toList()
        if (chain.any { it is SpkiPinMismatchException }) return NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, cause = e)
        if (chain.any { it is TrustFailureException || it is javax.net.ssl.SSLPeerUnverifiedException }) {
            return NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "tls"), cause = e)
        }
        if (connecting != null && (connecting.expired || (connecting.unfinished && chain.any { it is SocketTimeoutException }))) {
            return NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "connect_timeout"), isRetryable = true, cause = e)
        }
        return e
    }

    private suspend fun <T> runBlocking(call: Call, block: () -> T): T = coroutineScope {
        val done = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { if (!done.get()) call.cancel() }
        }
        try {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                try {
                    runInterruptible(block = block)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    throw e
                }
            }
        } finally {
            done.set(true)
            watcher.cancel()
        }
    }

    private fun readBounded(response: Response, limit: Int): ByteArray {
        val input = response.body?.byteStream() ?: return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) throw bodyTooLarge(limit)
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun bodyFlow(call: Call, response: Response, limit: Int, collected: AtomicBoolean): Flow<ByteArray> = flow {
        check(collected.compareAndSet(false, true)) { "a streaming body can be collected once" }
        val done = AtomicBoolean(false)
        coroutineScope {
            // A blocking read does not notice cancellation. Disconnecting ends it.
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { if (!done.get()) call.cancel() }
            }
            try {
                val input = response.body?.byteStream()
                var total = 0L
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = try {
                        runInterruptible { input?.read(buffer) ?: -1 }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        currentCoroutineContext().ensureActive()
                        throw e
                    }
                    if (n < 0) break
                    total += n
                    if (total > limit) throw bodyTooLarge(limit)
                    emit(buffer.copyOf(n))
                }
            } finally {
                done.set(true)
                watcher.cancel()
                response.close()
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun bodyTooLarge(limit: Int) = NearAIException(ErrorCode.API_BODY_TOO_LARGE, mapOf("limit" to limit))

    public companion object {
        public const val USER_AGENT: String = "inference-sdk-mobile"

        private const val MAX_PINNED_CLIENTS = 8

        private val CONNECT_LIMIT = 15.seconds

        private val DEFAULTS: OkHttpClient by lazy { OkHttpClient() }

        private val FIXED_HEADERS = listOf("User-Agent" to USER_AGENT, "Accept-Encoding" to "identity")
    }
}
