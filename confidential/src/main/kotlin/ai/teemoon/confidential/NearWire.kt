// android leads (docs/SDK_ADOPTION.md, step 8, 2026-12-22); iOS port pending (1.2.2). Until 1.2.1 this was an OkHttp client with a pin on top
// (teemoon/Confidential/GatewayTLS.swift, the chat session's challenge delegate).
package ai.teemoon.confidential

import ai.near.inference.HttpHeaders
import ai.near.inference.HttpTransport
import ai.near.inference.NearAIException
import ai.near.inference.TransportRequest
import ai.near.inference.okhttp.OkHttpTransport
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What a near.ai message, and the fetch of its reply's signature, goes out on: near.ai's shared SDK's transport. The pin to the gateway's
 * attested key is in the TLS handshake and is read again on the connection before the request is written; no redirect is followed; a request is
 * written once and never replayed; no TLS session is resumed. The system's trust and the host name are checked as before.
 *
 * A failure is an [IOException] here: a refused pin is [GatewayPinRefused], and nothing had been written (the SDK opens no second connection
 * for a request, so no earlier one can have carried it).
 */
class NearWire(private val transport: HttpTransport, private val departures: Departures? = null,
               /** A transport with no connection of its own yet, for a request that must not take one that has been used ([NewConnection]). */
               private val fresh: (() -> HttpTransport)? = null) {
    /** One answer. [body] can be collected once; [close] ends the connection and with it a collection in progress. */
    class Reply internal constructor(val status: Int, private val headers: HttpHeaders, val body: Flow<ByteArray>, private val end: () -> Unit) {
        fun header(name: String): String? = headers[name]
        fun close() = end()
    }

    /**
     * Sends [sealed] to [url], pinned to [pin] (lowercase hex; null: no gateway evidence, and the person said "send anyway"). [wait] is how long
     * the answer's head may take, and one read or write. [lastWord] is asked once the connection is up and checked, before the first byte: what
     * it throws is thrown here, and nothing was sent.
     */
    suspend fun post(url: String, headers: Map<String, String>, sealed: ByteArray, pin: String?, wait: Duration, lastWord: () -> Unit): Reply {
        val key = Departures.nameOf({ name -> headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value }, { sealed }) ?: throw E2EEError.EncryptionFailed
        val leaving = departures?.expect(key, pin, lastWord)
        try {
            val answer = asIO(leaving) { transport.stream(TransportRequest("POST", url, HttpHeaders(headers.toList()), sealed, wait, Int.MAX_VALUE, pin?.hexToBytes())) }
            check(pin, answer.peerSpkiSha256) { answer.close() }
            return Reply(answer.status, answer.headers, answer.body.catch { throw io(it) }, answer::close)
        } finally { departures?.gone(key) }
    }

    /** One small GET, a signature's, on the same terms. Under [NewConnection] it is dialled afresh. */
    suspend fun get(url: String, headers: Map<String, String>, pin: String?): Pair<Int, ByteArray> {
        val over = currentCoroutineContext()[NewConnection]?.let { fresh?.invoke() } ?: transport
        val answer = asIO(null) { over.send(TransportRequest("GET", url, HttpHeaders(headers.toList()), null, SIGNATURE_WAIT, pinnedSpkiSha256 = pin?.hexToBytes())) }
        check(pin, answer.peerSpkiSha256) {}
        return answer.status to answer.body
    }

    /** The request inside goes out on a connection of its own. */
    object NewConnection : CoroutineContext.Element, CoroutineContext.Key<NewConnection> { override val key: CoroutineContext.Key<*> get() = this }

    /** teemoon's own reading of what the transport says it spoke to, beside the SDK's two: an answer from anyone else is never read. */
    private fun check(pin: String?, peer: ByteArray?, close: () -> Unit) {
        if (pin != null && GatewayPin.decide(trustPassed = true, leafSPKI = peer?.toHex(), pins = setOf(pin)) != GatewayPin.Decision.ACCEPT) { close(); throw GatewayPinRefused() }
    }

    private suspend fun <T> asIO(leaving: Departures.Leaving?, block: suspend () -> T): T = try { block() } catch (e: NearAIException) {
        throw leaving?.refused ?: io(e)
    } catch (e: IOException) { throw leaving?.refused ?: e }

    /**
     * The gate's last look at one sealed request, on its connection. The request is sealed and handed over a few hundred milliseconds before
     * its connection is up (15 s at most), and a hard failure of near.ai's checks that lands in between still stops it (docs/SDK_ADOPTION.md,
     * section 4, row 6). A network interceptor runs with the connection chosen and its handshake done, and nothing of the request written. The
     * request is found by its client key: one per sealed request.
     */
    class Departures : Interceptor {
        class Leaving(val pin: String?, val lastWord: () -> Unit) { @Volatile var refused: IOException? = null }
        private val expected = ConcurrentHashMap<String, Leaving>()
        fun expect(clientKey: String, pin: String?, lastWord: () -> Unit): Leaving = Leaving(pin, lastWord).also { expected[clientKey] = it }
        fun gone(clientKey: String) { expected.remove(clientKey) }

        companion object {
            // external: a post-quantum request carries no client key, so its own sealed bytes name it
            fun nameOf(header: (String) -> String?, sealed: () -> ByteArray?): String? =
                header(CLIENT_KEY) ?: header(KEY_MODE)?.let { sealed()?.let { bytes -> java.security.MessageDigest.getInstance("SHA-256").digest(bytes).toHex() } }
        }

        override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
            val name = nameOf(chain.request()::header) { chain.request().body?.let { body -> okio.Buffer().also(body::writeTo).readByteArray() } }
            val sealed = chain.request().header(CLIENT_KEY) != null || chain.request().header(KEY_MODE) != null
            val leaving = name?.let(expected::get) ?: if (sealed) throw IOException("a sealed request nobody expected: not sent") else return chain.proceed(chain.request())
            try {
                if (leaving.pin != null) {
                    val leaf = (chain.connection()?.handshake()?.peerCertificates?.firstOrNull() as? X509Certificate)?.let { runCatching { it.encoded }.getOrNull() }?.let(TlsAttestationVerifier::spkiSha256)
                    if (GatewayPin.decide(trustPassed = true, leafSPKI = leaf, pins = setOf(leaving.pin)) != GatewayPin.Decision.ACCEPT) throw GatewayPinRefused()
                }
                leaving.lastWord()
            } catch (e: IOException) { leaving.refused = e; throw e }
            return chain.proceed(chain.request())
        }
    }

    companion object {
        private const val CLIENT_KEY = "X-Client-Pub-Key"
        private const val KEY_MODE = "X-Key-Mode"
        private val SIGNATURE_WAIT = 30.seconds

        /**
         * Over [client]'s settings: the cleartext gate, the key-header guard, and its limit for the dial, which the SDK would give the whole
         * wait. [trustRoots]: a test server's certificates in place of the system's.
         */
        fun over(client: OkHttpClient, trustRoots: java.security.KeyStore? = null): NearWire {
            val connect = client.connectTimeoutMillis
            val departures = Departures()
            val settings = client.newBuilder().apply { if (connect > 0) addInterceptor { chain -> chain.withConnectTimeout(connect, TimeUnit.MILLISECONDS).proceed(chain.request()) } }
                .addNetworkInterceptor(departures).build()
            // the SDK's transport keeps its connections to itself, so one that has none is one made new
            return NearWire(OkHttpTransport(settings, trustRoots), departures) { OkHttpTransport(settings, trustRoots) }
        }

        /**
         * The connection ended before the answer was whole: closed, or reset, after it was made. Not a time-out, no network, a certificate
         * that was refused, or anything near.ai answered (TLA+ SignatureRetry, `endsEarly`).
         */
        fun endsEarly(e: Throwable): Boolean {
            val chain = generateSequence(e) { it.cause.takeIf { c -> c !== it } }.take(16).toList()
            val never = chain.any { it is java.io.InterruptedIOException || it is GatewayPinRefused || it is javax.net.ssl.SSLHandshakeException ||
                it is javax.net.ssl.SSLPeerUnverifiedException || it is java.security.cert.CertificateException || it is java.net.UnknownHostException ||
                it is java.net.ConnectException || it is java.net.NoRouteToHostException }
            return !never && chain.any { it is java.io.EOFException || it is java.net.SocketException && it.message?.contains("reset", ignoreCase = true) == true ||
                it is java.net.ProtocolException && it.message == "unexpected end of stream" || it.javaClass.simpleName in setOf("StreamResetException", "ConnectionShutdownException") }
        }

        /** What went wrong as the app's own errors read it: the network's exception as it was, a refused pin as [GatewayPinRefused]. */
        internal fun io(e: Throwable): Throwable = when {
            e !is NearAIException -> e
            NearSdk.outcome(e, NearSdk.Leg.SEND) == NearSdk.Outcome.PIN_REFUSED -> GatewayPinRefused()
            // the SDK ends a dial of its own at its limit by cancelling the call, whose exception says "Canceled": to the person it is a time-out
            e.details["reason"] == "connect_timeout" -> java.net.SocketTimeoutException("timeout").apply { initCause(e) }
            else -> e.cause as? IOException ?: IOException(e.code.value, e)
        }
    }
}
