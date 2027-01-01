// docs/SDK_ADOPTION.md, step 8 (android leads, 2026-12-22; iOS port pending (1.2.2)): what a near.ai message goes out on, over a real TLS server.
package ai.teemoon.confidential

import ai.near.inference.testing.LocalTestServer
import ai.near.inference.testing.TestCertificate
import ai.teemoon.providers.TeemoonHttp
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

class NearWireTest {
    companion object {
        private lateinit var dir: File; private lateinit var a: TestCertificate; private lateinit var b: TestCertificate
        @BeforeClass @JvmStatic fun keys() { dir = Files.createTempDirectory("wire").toFile(); a = TestCertificate.generate(dir, "wa"); b = TestCertificate.generate(dir, "wb") }
        @AfterClass @JvmStatic fun gone() { dir.deleteRecursively() }
    }

    private val wire = NearWire.over(TeemoonHttp.builder().connectTimeout(5, TimeUnit.SECONDS).build(), TestCertificate.trustRoots(a, b))
    private val body = "sealed".toByteArray()
    private val pinA get() = a.spkiSha256.toHex()
    private var asked = 0
    private var key = 0
    private fun post(url: String, pin: String?, lastWord: () -> Unit = { asked++ }) = runBlocking {
        val r = wire.post(url, mapOf("X-Client-Pub-Key" to "k${key++}", "Authorization" to "Bearer secret"), body, pin, 5.seconds, lastWord)
        r.status to r.body.toList().joinToString("") { String(it) }
    }

    // protects: a post-quantum message, which carries no client key, gets the same last look on its connection, each by its own sealed bytes
    @Test fun aPostQuantumMessageGetsTheLastLookToo() = LocalTestServer(a).use { s ->
        fun post(sealed: String, lastWord: () -> Unit) = runBlocking { wire.post(s.url("/ok"), mapOf("X-Key-Mode" to "ephemeral", "X-Model-Pub-Key" to "03"), sealed.toByteArray(), pinA, 5.seconds, lastWord).status }
        assertEquals(200, post("one") { asked++ })
        assertEquals(1, asked)
        val refused = runCatching { post("two") { throw java.io.IOException("the gate says no") } }.exceptionOrNull()
        assertEquals("the gate says no", refused?.message)
        assertEquals("nothing of the refused one was written", listOf("one"), s.requests.map { String(it.body) })
        assertEquals(E2EEError.EncryptionFailed, runCatching { runBlocking { wire.post(s.url("/ok"), emptyMap(), body, pinA, 5.seconds) {} } }.exceptionOrNull())
    }

    // protects: a sealed request the last look can't name is refused, never passed without its pin check and last word
    @Test fun aSealedRequestNobodyExpectedIsNotSent() = LocalTestServer(a).use { s ->
        val trust = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply { init(TestCertificate.trustRoots(a, b)) }
        val client = TeemoonHttp.builder().addNetworkInterceptor(NearWire.Departures())
            .sslSocketFactory(javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory, trust.trustManagers.first() as javax.net.ssl.X509TrustManager).build()
        fun sent(header: String?) = runCatching { client.newCall(okhttp3.Request.Builder().url(s.url("/ok")).apply { header?.let { header(it, "x") } }
            .post(body.toRequestBody(null)).build()).execute().use { it.code } }
        assertEquals(200, sent(null).getOrThrow())
        for (header in listOf("X-Key-Mode", "X-Client-Pub-Key")) assertEquals(header, "a sealed request nobody expected: not sent", sent(header).exceptionOrNull()?.message)
        assertEquals("only the unsealed one was written", 1, s.requests.size)
    }

    @Test fun aPinnedMessageIsWrittenOnceAndAnswered() = LocalTestServer(a).use { s ->
        assertEquals(200 to "ok", post(s.url("/ok"), pinA))
        assertEquals("asked on the connection, before the first byte", 1, asked)
        assertEquals("POST", s.requests.single().method); assertArrayEquals(body, s.requests.single().body)
    }

    // protects: "nothing was sent" (the sealed-mark rule, 2026-12-18): a gateway with another key gets no byte of the message or of the API key,
    // on a new connection and on one that comes after its certificate was renewed
    @Test fun anotherKeyGetsNoByte() {
        LocalTestServer(b).use { s ->
            assertTrue(runCatching { post(s.url("/ok"), pinA) }.exceptionOrNull() is GatewayPinRefused)
            assertTrue(runCatching { runBlocking { wire.get(s.url("/ok"), mapOf("Authorization" to "Bearer secret"), pinA) } }.exceptionOrNull() is GatewayPinRefused)
            assertEquals(0L, s.applicationBytes); assertEquals("the gate is not asked about a connection that is refused", 0, asked)
        }
        LocalTestServer(a, b).use { s ->
            assertEquals(200, post(s.url("/switch-key-and-close"), pinA).first)
            val before = s.applicationBytes
            val refused = runCatching { post(s.url("/ok"), pinA) }.exceptionOrNull()
            assertTrue("$refused", refused is GatewayPinRefused); assertFalse((refused as GatewayPinRefused).requestBytesWritten)
            assertEquals(before, s.applicationBytes); assertEquals(1, s.requests.size)
        }
    }

    // protects: no redirect on a near.ai send: a 3xx, to the same origin or another, is the answer
    @Test fun noRedirectIsFollowed() {
        LocalTestServer(a).use { s ->
            for (code in listOf(301, 302, 303, 307, 308)) for (pin in listOf(pinA, null)) {
                val before = s.requests.size
                assertEquals("$code", code, post(s.url("/redirect/$code"), pin).first)
                assertEquals("$code: one request, no follow-up", before + 1, s.requests.size)
            }
        }
    }

    // protects: a hard failure that lands while the connection is being made stops the message (docs/SDK_ADOPTION.md, section 4, row 6)
    @Test fun aStopOnTheConnectionSendsNoByte() = LocalTestServer(a).use { s ->
        val stop = SealRevoked("sending is blocked until this re-verifies.", afterARequest = false)
        assertSame(stop, runCatching { post(s.url("/ok"), pinA) { throw stop } }.exceptionOrNull())
        assertEquals("the connection was up", 1, s.connections); assertEquals(0L, s.applicationBytes)
        assertEquals("and the next message is its own", 200, post(s.url("/ok"), pinA).first)
    }

    /** The person's stop closes the connection the server is still holding. */
    @Test fun aStoppedTurnClosesItsConnection() = LocalTestServer(a).use { s ->
        runBlocking {
            val turn = launch(kotlinx.coroutines.Dispatchers.IO) { wire.post(s.url("/hang"), mapOf("X-Client-Pub-Key" to "h"), body, pinA, 60.seconds) {} }
            while (s.requests.isEmpty()) kotlinx.coroutines.delay(5)
            turn.cancel(); turn.join()
        }
        assertTrue(s.awaitHangClosed(5))
    }

    /** protects: a connection that never stood reads as the time-out it is: the SDK cancels the dial at its limit, and OkHttp's own word for that, "Canceled", is a stop's. */
    @Test fun aDialThatRanOutOfTimeIsATimeOut() {
        val ended = ai.near.inference.NearAIException(ai.near.inference.ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "connect_timeout"), isRetryable = true, cause = java.io.IOException("Canceled"))
        assertTrue(NearWire.io(ended) is java.net.SocketTimeoutException)
        val nvidia = ai.near.inference.NearAIException(ai.near.inference.ErrorCode.GPU_NRAS_REQUEST_FAILED, mapOf("collateral" to "verdict", "reason" to "unreachable"), isRetryable = true, cause = ended)
        assertEquals(NrasOutcome.Unreachable(TransportStatus.Transport("timedOut")), NearSdkNvidia.refused(nvidia))
        // and over a real socket: a server that takes the connection and never speaks TLS
        // its address, not "localhost": where that is ::1 too, nothing listens there and the refusal hides the time-out
        java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress()).use { silent ->
            val e = runCatching { runBlocking { wire.post("https://127.0.0.1:${silent.localPort}/ok", mapOf("X-Client-Pub-Key" to "t"), body, pinA, 1.seconds) { asked++ } } }.exceptionOrNull()
            assertTrue("$e", e is java.net.SocketTimeoutException); assertEquals(0, asked)
        }
    }

    /** The system's trust first: the pinned key in a chain the system refuses is still refused, as an ordinary network failure. */
    @Test fun aPinnedKeyTheSystemDoesNotTrustIsRefused() = LocalTestServer(a).use { s ->
        val untrusting = NearWire.over(TeemoonHttp.builder().build(), TestCertificate.trustRoots(b))
        val e = runCatching { runBlocking { untrusting.get(s.url("/ok"), emptyMap(), pinA) } }.exceptionOrNull()
        assertTrue("$e", e is java.io.IOException && e !is GatewayPinRefused); assertEquals(0L, s.applicationBytes)
    }
}
