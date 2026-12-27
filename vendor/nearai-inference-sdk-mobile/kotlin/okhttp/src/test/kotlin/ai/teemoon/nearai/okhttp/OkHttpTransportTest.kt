package ai.teemoon.nearai.okhttp

import ai.teemoon.nearai.*
import ai.teemoon.nearai.testing.LocalTestServer
import ai.teemoon.nearai.testing.TestCertificate
import ai.teemoon.nearai.testing.TransportConformance
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OkHttpTransportTest {
    private val work = Files.createTempDirectory("okhttp-conformance").toFile()

    private fun transportFor(roots: List<TestCertificate>) =
        if (roots.isEmpty()) OkHttpTransport() else OkHttpTransport(OkHttpClient(), TestCertificate.trustRoots(*roots.toTypedArray()))

    @Test fun passesTransportConformance() {
        val results = TransportConformance.run(work) { transportFor(it) }
        results.forEach { println("conformance (okhttp): $it") }
        assertEquals(TransportConformance.CASES, results.map { it.case })
        assertTrue(results.none { !it.passed && !it.skipped }, results.filter { !it.passed && !it.skipped }.joinToString("\n"))
        assumeTrue(results.none { it.skipped }, results.filter { it.skipped }.joinToString("\n"))
    }

    @Test fun aHeaderFieldThatIsNoTokenNeverLeaves() = runBlocking<Unit> {
        LocalTestServer().use { s ->
            val bad = listOf("Authorization " to "Bearer s", "X-Api-Key\r\nFoo" to "v", "" to "v", "X-Ok" to "a\r\nInjected: b", "X-Ok" to "a\u0000b", "X:Y" to "v")
            for ((name, value) in bad) {
                val request = TransportRequest("GET", s.url("/ok"), HttpHeaders(listOf(name to value)), purpose = RequestPurpose.INFERENCE)
                for (streaming in listOf(false, true)) {
                    val error = kotlin.test.assertFailsWith<NearAIException>(name) { if (streaming) OkHttpTransport().stream(request) else OkHttpTransport().send(request) }
                    assertTrue(error.code == ErrorCode.API_INVALID_INPUT && error.details["field"] == "headers", "$name: $error ${error.details}")
                }
            }
            assertEquals(0, s.connections, "a request with such a field connected")
        }
    }

    @Test fun pinIsCheckedOnAReusedKeepAliveConnection() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "ra")
        val b = TestCertificate.generate(work, "rb")
        LocalTestServer(a).use { s ->
            val t = transportFor(listOf(a, b))
            fun get(pin: ByteArray?) = TransportRequest("GET", s.url("/ok"), pinnedSpkiSha256 = pin, purpose = RequestPurpose.INFERENCE)
            t.send(get(a.spkiSha256))
            assertTrue(t.send(get(a.spkiSha256)).peerSpkiSha256!!.contentEquals(a.spkiSha256))
            assertEquals(1, s.connections, "the second request did not reuse the connection, so this test proves nothing")
            val bytes = s.applicationBytes
            assertEquals(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, assertFailsWith<NearAIException> { t.send(get(b.spkiSha256)) }.code)
            Thread.sleep(150)
            assertEquals(2, s.requests.size, "the refused request reached the server")
            assertEquals(bytes, s.applicationBytes, "the refused request wrote bytes")
            assertEquals(200, t.send(get(null)).status)
            assertEquals(200, t.send(get(a.spkiSha256)).status)
        }
    }

    @Test fun thePeerIsTheObservedKeyAndAStreamedBodyArrives() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "pa")
        LocalTestServer(a).use { s ->
            val t = transportFor(listOf(a))
            val response = t.stream(TransportRequest("GET", s.url("/big?n=40000"), purpose = RequestPurpose.INFERENCE))
            assertTrue(response.peerSpkiSha256!!.contentEquals(a.spkiSha256))
            assertEquals(40000, response.body.fold(0) { n, piece -> n + piece.size })
            val bounded = t.stream(TransportRequest("GET", s.url("/big?n=40000"), maxResponseBytes = 1000, purpose = RequestPurpose.INFERENCE))
            assertEquals(ErrorCode.API_BODY_TOO_LARGE, assertFailsWith<NearAIException> { bounded.body.fold(0) { n, piece -> n + piece.size } }.code)
            val unread = t.stream(TransportRequest("GET", s.url("/ok"), purpose = RequestPurpose.INFERENCE))
            unread.close()
            unread.close()
        }
        assertEquals(
            ErrorCode.API_INVALID_INPUT,
            assertFailsWith<NearAIException> {
                transportFor(emptyList()).send(TransportRequest("GET", "http://127.0.0.1:1/x", pinnedSpkiSha256 = ByteArray(32), purpose = RequestPurpose.INFERENCE))
            }.code,
        )
    }

    @Test fun a503WithRetryAfterZeroIsNotSentAgainAndKeepsItsHeader() = runBlocking<Unit> {
        val requests = AtomicInteger(0)
        ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val serving = thread(isDaemon = true) {
                try {
                    while (true) {
                        val client = server.accept()
                        thread(isDaemon = true) {
                            try {
                                client.use {
                                    val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                                    while (true) {
                                        var line = input.readLine() ?: break
                                        while (line.isNotEmpty()) line = input.readLine() ?: break
                                        requests.incrementAndGet()
                                        client.getOutputStream().write("HTTP/1.1 503 Busy\r\nRetry-After: 0\r\nContent-Length: 0\r\n\r\n".toByteArray())
                                        client.getOutputStream().flush()
                                    }
                                }
                            } catch (e: Exception) {
                            }
                        }
                    }
                } catch (e: Exception) {
                }
            }
            val url = "http://127.0.0.1:${server.localPort}/busy"
            val response = OkHttpTransport().send(TransportRequest("GET", url, purpose = RequestPurpose.INFERENCE))
            assertEquals(503, response.status)
            assertEquals("0", response.headers["Retry-After"])
            Thread.sleep(150)
            assertEquals(1, requests.get(), "the transport sent the request again")
            requests.set(0)
            OkHttpClient().newCall(okhttp3.Request.Builder().url(url).build()).execute().close()
            assertEquals(2, requests.get(), "OkHttp no longer retries a 503 with Retry-After: 0 by itself; the transport's interceptor may go")
            server.close()
            serving.join(1000)
        }
    }

    @Test fun theGivenClientsHostNameVerifierAndPinnerAreReplaced() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "ha")
        val given = OkHttpClient.Builder()
            .hostnameVerifier { _, _ -> false }
            .certificatePinner(okhttp3.CertificatePinner.Builder().add("127.0.0.1", "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=").build())
            .build()
        LocalTestServer(a).use { s ->
            val transport = OkHttpTransport(given, TestCertificate.trustRoots(a))
            val response = transport.send(TransportRequest("GET", s.url("/ok"), pinnedSpkiSha256 = a.spkiSha256, purpose = RequestPurpose.INFERENCE))
            assertEquals(200, response.status)
            assertEquals(200, transport.send(TransportRequest("GET", s.url("/ok"), purpose = RequestPurpose.ATTESTATION)).status)
        }
    }

    @Test fun aHandshakeThatNeverEndsRunsOutTheConnectLimitNotTheRequestsTimeout() = runBlocking<Unit> {
        assertEquals(15.seconds, OkHttpTransport().connectLimit, "the shipped limit")
        for (drip in listOf(false, true)) StalledTlsServer(drip).use { s ->
            val t = OkHttpTransport().apply { connectLimit = 700.milliseconds }
            for (streaming in listOf(false, true)) {
                val request = TransportRequest("POST", s.url, HttpHeaders.of("Authorization" to "Bearer sk-secret"), "the prompt".toByteArray(),
                    timeout = 60.seconds, purpose = RequestPurpose.INFERENCE)
                val started = System.nanoTime()
                val e = assertFailsWith<NearAIException>("drip $drip") { if (streaming) t.stream(request) else t.send(request) }
                val millis = (System.nanoTime() - started) / 1_000_000
                assertTrue(millis in 600..20_000, "drip $drip: ended after $millis ms")
                assertEquals(ErrorCode.API_TRANSPORT_FAILED, e.code)
                assertEquals("connect_timeout", e.details["reason"])
                assertTrue(e.isRetryable)
                assertTrue(generateSequence<Throwable>(e) { it.cause }.none { "sk-secret" in it.toString() || "the prompt" in it.toString() })
            }
            assertTrue(s.awaitClientLeft(), "the connection stayed open")
            assertTrue(s.recordTypes().let { it.isNotEmpty() && 23 !in it }, "${s.recordTypes()}")
        }
    }

    @Test fun aShorterTimeoutBoundsTheConnectionToo() = runBlocking<Unit> {
        StalledTlsServer(drip = true).use { s ->
            val e = assertFailsWith<NearAIException> { OkHttpTransport().send(TransportRequest("GET", s.url, timeout = 500.milliseconds, purpose = RequestPurpose.ATTESTATION)) }
            assertEquals("connect_timeout", e.details["reason"])
        }
    }

    @Test fun anAnswerMayTakeLongerThanTheConnectLimit() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "slow")
        LocalTestServer(a).use { s ->
            val t = transportFor(listOf(a)).apply { connectLimit = 900.milliseconds }
            t.send(TransportRequest("GET", s.url("/ok"), pinnedSpkiSha256 = a.spkiSha256, purpose = RequestPurpose.INFERENCE))
            val slow = TransportRequest("GET", s.url("/hang"), timeout = 2500.milliseconds, pinnedSpkiSha256 = a.spkiSha256, purpose = RequestPurpose.INFERENCE)
            val e = assertFailsWith<Exception> { t.send(slow) }
            assertTrue(e !is NearAIException, "the wait for an answer was ended by the connect limit: $e")
            assertEquals(2, s.requests.size)
        }
    }

    @Test fun cancellingDuringTheHandshakeClosesTheConnection() = runBlocking<Unit> {
        StalledTlsServer(drip = false).use { s ->
            val call = launch(Dispatchers.Default) { OkHttpTransport().send(TransportRequest("GET", s.url, timeout = 60.seconds, purpose = RequestPurpose.ATTESTATION)) }
            val deadline = System.nanoTime() + 10_000_000_000
            while (s.recordTypes().isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
            val started = System.nanoTime()
            call.cancelAndJoin()
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000, "the cancelled call went on")
            assertTrue(s.awaitClientLeft(), "the connection stayed open")
        }
    }

    @Test fun anAppsNetworkInterceptorIsTheLastLookBeforeTheFirstByte() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "look")
        LocalTestServer(a).use { s ->
            val written = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())
            val refuse = java.util.concurrent.atomic.AtomicBoolean(false)
            val client = OkHttpClient.Builder().addNetworkInterceptor { chain ->
                checkNotNull(chain.connection()?.handshake())
                written += s.connections to s.requests.size
                Thread.sleep(300)
                if (refuse.get()) {
                    chain.call().cancel()
                    throw java.io.IOException("the place was changed")
                }
                chain.proceed(chain.request())
            }.build()
            val t = OkHttpTransport(client, TestCertificate.trustRoots(a)).apply { connectLimit = 250.milliseconds }
            fun post(pin: ByteArray) = TransportRequest("POST", s.url("/ok"), body = "{}".toByteArray(), pinnedSpkiSha256 = pin, purpose = RequestPurpose.INFERENCE)
            t.connectLimit = 15.seconds
            t.send(post(a.spkiSha256))
            t.connectLimit = 250.milliseconds
            t.send(post(a.spkiSha256))
            assertEquals(listOf(1 to 0, 1 to 1), written.toList(), "before each write, the second on the reused connection")
            val bytes = s.applicationBytes
            refuse.set(true)
            val e = assertFailsWith<java.io.IOException> { t.send(post(a.spkiSha256)) }
            assertEquals("the place was changed", e.message)
            Thread.sleep(200)
            assertEquals(bytes, s.applicationBytes, "a refused request wrote bytes")
            refuse.set(false)
            t.connectLimit = 15.seconds
            t.send(post(a.spkiSha256))
            assertEquals(2, s.connections, "the refused request's connection was kept")
            val looks = written.size
            assertFailsWith<NearAIException> { t.send(post(ByteArray(32))) }
            assertEquals(looks, written.size, "asked about a connection whose key is not the pin")
        }
    }
}

internal class StalledTlsServer(private val drip: Boolean) : AutoCloseable {
    private val listener = java.net.ServerSocket(0, 50, java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    private val received = java.io.ByteArrayOutputStream()
    private val clientLeft = java.util.concurrent.CountDownLatch(1)
    val url: String get() = "https://127.0.0.1:${listener.localPort}/ok"

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = try { listener.accept() } catch (e: java.io.IOException) { break }
                if (drip) thread(isDaemon = true) {
                    try {
                        client.getOutputStream().apply { write(byteArrayOf(0x16, 3, 3, 0x40, 0)); flush() }
                        while (true) { Thread.sleep(50); client.getOutputStream().apply { write(2); flush() } }
                    } catch (e: java.io.IOException) { }
                }
                thread(isDaemon = true) {
                    try {
                        val buffer = ByteArray(4096)
                        while (true) {
                            val n = client.getInputStream().read(buffer)
                            if (n < 0) break
                            synchronized(received) { received.write(buffer, 0, n) }
                        }
                    } catch (e: java.io.IOException) { }
                    clientLeft.countDown()
                }
            }
        }
    }

    fun awaitClientLeft(): Boolean = clientLeft.await(10, java.util.concurrent.TimeUnit.SECONDS)

    fun recordTypes(): List<Int> {
        val bytes = synchronized(received) { received.toByteArray() }
        val types = mutableListOf<Int>()
        var at = 0
        while (at + 5 <= bytes.size) {
            types += bytes[at].toInt()
            at += 5 + ((bytes[at + 3].toInt() and 255) shl 8) + (bytes[at + 4].toInt() and 255)
        }
        return types
    }

    override fun close() = listener.close()
}
